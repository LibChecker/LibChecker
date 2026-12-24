package com.absinthe.libchecker.data.statistics

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.AdaptiveIconDrawable
import android.util.LruCache
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.model.sameInstalledVersion
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDexClassQuery
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticManifestElement
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticStringOperator
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticStringPattern
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticArtifactQuery
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticEvidenceRepository
import com.absinthe.libchecker.utils.IntentFilterUtils
import com.absinthe.libchecker.utils.apk.ArtifactRevision
import com.absinthe.libchecker.utils.dex.BoundedDexFile
import com.absinthe.libchecker.utils.dex.IndexedMethodCode
import com.absinthe.libchecker.utils.dex.MAX_BUFFERED_DEX_BYTES
import com.absinthe.libchecker.utils.dex.ZipDexContainer2
import com.absinthe.libchecker.utils.dex.openDexArchive
import com.absinthe.libchecker.utils.dex.sharedDexReadBudget
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.manifest.ApplicationReader
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.Reference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import java.io.File
import timber.log.Timber

class AndroidStatisticEvidenceRepository(
  private val packageManager: PackageManager,
  private val installedAppRepository: InstalledAppRepository,
  private val openDex: (File) -> IZipFile = ::openDexArchive
) : StatisticEvidenceRepository {
  private val dexMatchCache = LruCache<DexMatchCacheKey, Boolean>(DEX_CACHE_SIZE)
  private val archiveEntryMatchCache =
    LruCache<ArchiveEntryMatchCacheKey, Boolean>(ARCHIVE_ENTRY_CACHE_SIZE)
  private val manifestActionCache = LruCache<ArtifactRevision, Set<String>>(MANIFEST_CACHE_SIZE)
  private val manifestAttributeCache =
    LruCache<ArtifactRevision, Map<String, Any>>(MANIFEST_CACHE_SIZE)

  override fun matchesAll(
    item: LCItem,
    queries: Set<StatisticArtifactQuery>,
    checkCancellation: () -> Unit
  ): Map<StatisticArtifactQuery, Boolean> {
    checkCancellation()
    if (queries.isEmpty()) return emptyMap()
    val packageName = item.packageName
    fun permissions() = installedPermissionsInfo(packageName)?.takeIf { it.sameInstalledVersion(item) }
    val packageEvidenceOnly = queries.all {
      it is StatisticArtifactQuery.RequestedPermissions || it is StatisticArtifactQuery.ApplicationIconTraits
    }
    if (packageEvidenceOnly && queries.any { it is StatisticArtifactQuery.RequestedPermissions }) {
      val info = permissions() ?: return emptyMap()
      return evaluate(AnalysisSource.Installed(info), queries, {}, checkCancellation) { info }
    }
    val packageInfo = installedAppRepository.getPackageInfo(packageName)?.takeIf { it.sameInstalledVersion(item) } ?: return emptyMap()
    return evaluate(AnalysisSource.Installed(packageInfo), queries, {}, checkCancellation, ::permissions)
  }

  override fun matchesAll(
    source: AnalysisSource,
    queries: Set<StatisticArtifactQuery>,
    onProgress: (Int) -> Unit,
    checkCancellation: () -> Unit
  ): Map<StatisticArtifactQuery, Boolean> = evaluate(source, queries, onProgress, checkCancellation) { source.info }

  private fun installedPermissionsInfo(packageName: String): PackageInfo? = installedAppRepository.getPackageInfo(
    packageName,
    PackageManager.GET_PERMISSIONS,
    resolveFrozenArchiveInfo = false
  )

  private fun evaluate(
    source: AnalysisSource,
    queries: Set<StatisticArtifactQuery>,
    onProgress: (Int) -> Unit,
    checkCancellation: () -> Unit,
    permissionInfo: () -> PackageInfo?
  ): Map<StatisticArtifactQuery, Boolean> {
    checkCancellation()
    val packageInfo = source.info
    if (source is AnalysisSource.Preview || queries.isEmpty()) {
      onProgress(100)
      return emptyMap()
    }
    val results = LinkedHashMap<StatisticArtifactQuery, Boolean>(queries.size)
    return runCatching {
      checkCancellation()
      onProgress(0)
      val permissionQueries = queries.filterIsInstance<StatisticArtifactQuery.RequestedPermissions>()
      if (permissionQueries.isNotEmpty()) {
        val permissions = readPackageEvidence(packageInfo.packageName) {
          permissionInfo()?.let { info ->
            val flags = info.requestedPermissionsFlags
            info.requestedPermissions.orEmpty().filterIndexedTo(mutableSetOf()) { index, _ ->
              val permissionFlags = flags?.getOrNull(index) ?: 0
              permissionFlags and PackageInfo.REQUESTED_PERMISSION_IMPLICIT == 0
            }
          }
        }
        if (permissions != null) permissionQueries.forEach { query -> results[query] = query.names.any(permissions::contains) }
      }
      checkCancellation()
      val resolved by lazy(LazyThreadSafetyMode.NONE) { source.resolveApks(checkCancellation) }
      val iconQueries = queries.filterIsInstance<StatisticArtifactQuery.ApplicationIconTraits>()
      if (iconQueries.isNotEmpty()) {
        val info = packageInfo.applicationInfo
        val adaptive = when {
          info == null -> null

          info.icon == 0 -> false

          else -> readPackageEvidence(packageInfo.packageName) {
            val icon = if (source is AnalysisSource.Archive) {
              packageManager.getResourcesForApplication(resolved.forResources(info)).getDrawable(info.icon, null)
            } else {
              packageManager.getDrawable(info.packageName, info.icon, info)
            }
            icon?.let { it is AdaptiveIconDrawable }
          }
        }
        if (adaptive != null) iconQueries.forEach { query -> results[query] = adaptive && "adaptive" in query.names }
      }
      checkCancellation()

      if (permissionQueries.size + iconQueries.size == queries.size) {
        onProgress(100)
        return results
      }
      val members = resolved
      val version = members.revision.takeIf { members.files.isNotEmpty() }
      val nativeQueries = queries.filterIsInstance<StatisticArtifactQuery.NativeLibrary>()
      if (nativeQueries.isNotEmpty()) {
        var complete = members.complete
        val libraryNames = if (source is AnalysisSource.Archive) {
          val entries = nativeQueries.associate { query ->
            query.name to NativeLibraryAnalyzer.STRING_ABI_MAP.keys.map { abi -> "lib/$abi/${query.name}" }
          }
          val found = readArchiveEntries(members.files, entries.values.flatten().toSet(), checkCancellation) { complete = false }
          entries.filterValues { names -> names.any(found::contains) }.keys
        } else {
          NativeLibraryAnalyzer.readNativeDirLibs(packageInfo, checkCancellation, members.splits) { complete = false }
            .mapTo(mutableSetOf()) { it.name }
        }
        nativeQueries.forEach { query ->
          val found = query.name in libraryNames
          if (found || complete) results[query] = found
        }
      }
      checkCancellation()
      onProgress(NATIVE_PROGRESS)

      val archiveQueries = queries.filterIsInstance<StatisticArtifactQuery.ArchiveEntries>()
      if (archiveQueries.isNotEmpty() && version != null) {
        val requestedNames = archiveQueries.flatMapTo(LinkedHashSet(), StatisticArtifactQuery.ArchiveEntries::names)
        val matches = LinkedHashMap<String, Boolean>(requestedNames.size)
        val pendingNames = LinkedHashSet<String>()
        requestedNames.forEach { name ->
          val cached = if (members.complete) archiveEntryMatchCache[ArchiveEntryMatchCacheKey(packageInfo.packageName, version, name)] else null
          if (cached == null) {
            pendingNames += name
          } else {
            matches[name] = cached
          }
        }
        if (pendingNames.isNotEmpty()) {
          var complete = members.complete
          val foundNames = readArchiveEntries(members.files, pendingNames, checkCancellation) { complete = false }
          val cacheable = complete && version.isCurrent()
          pendingNames.forEach { name ->
            val matched = name in foundNames
            if (matched || complete) matches[name] = matched
            if (cacheable) archiveEntryMatchCache.put(ArchiveEntryMatchCacheKey(packageInfo.packageName, version, name), matched)
          }
        }
        archiveQueries.forEach { query ->
          val found = query.names.any { name -> matches[name] == true }
          if (found || query.names.all(matches::containsKey)) results[query] = found
        }
      }
      checkCancellation()
      onProgress(ARCHIVE_ENTRY_PROGRESS)

      val manifestQueries = queries.filterIsInstance<StatisticArtifactQuery.ManifestReceiverActions>()
      if (manifestQueries.isNotEmpty() && version != null) {
        var complete = members.complete
        val actions = manifestActionCache[version]?.takeIf { complete } ?: readManifestReceiverActions(members.files.map(File::getPath), checkCancellation) { complete = false }
          .also { actions -> if (complete && version.isCurrent()) manifestActionCache.put(version, actions) }
        manifestQueries.forEach { query ->
          val found = query.actions.any(actions::contains)
          if (found || complete) results[query] = found
        }
      }

      val manifestAttributeQueries =
        queries.filterIsInstance<StatisticArtifactQuery.ManifestAttribute>()
      if (manifestAttributeQueries.isNotEmpty() && version != null) {
        var complete = true
        val properties = manifestAttributeCache[version] ?: readApplicationManifestProperties(version.sourcePaths, checkCancellation) { complete = false }
          .also { properties -> if (complete && version.isCurrent()) manifestAttributeCache.put(version, properties) }
        val resources by lazy(LazyThreadSafetyMode.NONE) {
          readPackageEvidence(packageInfo.packageName) {
            packageInfo.applicationInfo?.let { app ->
              packageManager.getResourcesForApplication(if (source is AnalysisSource.Archive) members.forResources(app) else app)
            }
          }
        }
        manifestAttributeQueries.forEach { query ->
          val attribute = query.query
          val rawValue = if (attribute.element == StatisticManifestElement.APPLICATION) {
            properties[attribute.name.substringAfter(':')]
          } else {
            null
          }
          val actual = resolveManifestBooleanValue(rawValue) { resourceId ->
            readPackageEvidence(packageInfo.packageName) { resources?.getBoolean(resourceId) }
          }
          // A missing attribute on a readable manifest differs from an unresolved resource.
          if (actual != null || (complete && rawValue == null)) results[query] = actual == attribute.boolean
        }
      }
      checkCancellation()
      onProgress(MANIFEST_PROGRESS)

      val dexQueries = queries.filterIsInstance<StatisticArtifactQuery.DexClasses>()
      if (dexQueries.isNotEmpty() && version != null) {
        val pending = mutableListOf<StatisticArtifactQuery.DexClasses>()
        dexQueries.forEach { query ->
          val cached = if (members.complete) dexMatchCache[DexMatchCacheKey(version, query.queries)] else null
          if (cached == null) {
            pending += query
          } else {
            results[query] = cached
          }
        }
        if (pending.isNotEmpty()) {
          var complete = members.complete
          val matches = matchesDexClassGroups(
            onIncomplete = { complete = false },
            sourceFiles = members.files,
            queryGroups = pending,
            checkCancellation = checkCancellation,
            onProgress = { dexProgress ->
              checkCancellation()
              onProgress(
                MANIFEST_PROGRESS +
                  dexProgress * (DEX_PROGRESS - MANIFEST_PROGRESS) / 100
              )
            }
          )
          val cacheable = complete && version.isCurrent()
          matches.forEach { (query, matched) ->
            if (matched || complete) results[query] = matched
            if (cacheable) dexMatchCache.put(DexMatchCacheKey(version, query.queries), matched)
          }
        }
      }
      checkCancellation()
      onProgress(DEX_PROGRESS)

      checkCancellation()
      if (version != null && !version.isCurrent(requireReadable = false)) {
        // Never combine evidence from a file replaced mid-read with another stage.
        return emptyMap()
      }
      onProgress(100)
      results
    }.getOrElseRecoverable { error ->
      Timber.e(error)
      checkCancellation()
      onProgress(100)
      results
    }
  }

  private inline fun <T> readPackageEvidence(packageName: String, read: () -> T): T? = runCatching {
    read()
  }.getOrElseRecoverable { error ->
    Timber.w(error, "Unable to read statistic evidence for %s", packageName)
    null
  }

  private fun matchesDexClassGroups(
    onIncomplete: () -> Unit,
    sourceFiles: List<File>,
    queryGroups: List<StatisticArtifactQuery.DexClasses>,
    checkCancellation: () -> Unit,
    onProgress: (Int) -> Unit
  ): Map<StatisticArtifactQuery.DexClasses, Boolean> {
    if (queryGroups.isEmpty()) return emptyMap()
    val results = queryGroups.associateWithTo(LinkedHashMap()) { false }
    val unmatchedGroups = queryGroups.toMutableSet()
    val readableSourceFiles = sourceFiles.filter(File::isFile)
    if (readableSourceFiles.size != sourceFiles.size) onIncomplete()
    if (readableSourceFiles.isEmpty()) {
      checkCancellation()
      onProgress(100)
      return results
    }
    var lastProgress = 0

    fun reportProgress(
      fileIndex: Int,
      entryIndex: Int,
      entryCount: Int,
      classIndex: Int,
      classCount: Int
    ) {
      val fileProgress = (
        entryIndex.toDouble() +
          (classIndex + 1).toDouble() / classCount.coerceAtLeast(1)
        ) / entryCount.coerceAtLeast(1)
      val progress = (
        (fileIndex.toDouble() + fileProgress) * 100 / readableSourceFiles.size
        ).toInt().coerceIn(0, 100)
      if (progress > lastProgress) {
        lastProgress = progress
        checkCancellation()
        onProgress(progress)
      }
    }

    fun scanEntry(dexFile: BoundedDexFile, progress: (Int, Int) -> Unit) {
      val stringSection = dexFile.stringSection
      val eligibleQueries = unmatchedGroups.associateWith { group ->
        group.queries.filter { query ->
          checkCancellation()
          query.stringConstants.isEmpty() ||
            query.stringConstants.any { constant -> stringSection.binarySearch(constant) >= 0 }
        }
      }.filterValues { it.isNotEmpty() }
      if (eligibleQueries.isEmpty()) return
      val matcher = DexClassMatcher(eligibleQueries, checkCancellation, onIncomplete) { group ->
        results[group] = true
        unmatchedGroups -= group
      }
      val candidates = matcher.methodCandidates(dexFile)
      val classCount = dexFile.classes.size.coerceAtLeast(1)
      for ((classIndex, classDef) in dexFile.classes.withIndex()) {
        if (classIndex % DEX_PROGRESS_CLASS_INTERVAL == 0) checkCancellation()
        matcher.scan(classDef, candidates)
        if (classIndex % DEX_PROGRESS_CLASS_INTERVAL == 0) progress(classIndex, classCount)
        if (matcher.complete) break
      }
    }

    readableSourceFiles.forEachIndexed { fileIndex, sourceFile ->
      checkCancellation()
      if (unmatchedGroups.isEmpty()) {
        onProgress(100)
        return results
      }
      runCatching {
        openDex(sourceFile).use { zip ->
          val container = ZipDexContainer2(sourceFile, Opcodes.getDefault(), zip, MAX_BUFFERED_DEX_BYTES, checkCancellation)
          val entries = container.dexEntryNames
          for ((entryIndex, name) in entries.withIndex()) {
            checkCancellation()
            if (unmatchedGroups.isEmpty()) break
            runCatching {
              val entry = checkNotNull(zip.getEntry(name))
              // dexlib keeps the underlying byte array alive while visiting classes.
              sharedDexReadBudget.withEntry(entry.size, checkCancellation) {
                val dexFile = BoundedDexFile(checkNotNull(container.getEntry(name)).dexFile)
                scanEntry(dexFile) { index, count ->
                  reportProgress(fileIndex, entryIndex, entries.size, index, count)
                }
              }
            }.getOrElseRecoverable { error ->
              onIncomplete()
              Timber.w(error, "Unable to scan statistic DEX entry %s from %s", name, sourceFile)
            }
            reportProgress(fileIndex, entryIndex, entries.size, 0, 1)
          }
        }
      }.getOrElseRecoverable { error ->
        onIncomplete()
        Timber.w(error, "Unable to scan statistic DEX evidence from %s", sourceFile)
      }
      reportProgress(fileIndex, 0, 1, 0, 1)
    }
    onProgress(100)
    return results
  }

  private fun readManifestReceiverActions(sourcePaths: List<String>, checkCancellation: () -> Unit, onIncomplete: () -> Unit): Set<String> {
    return IntentFilterUtils.readComponents(sourcePaths, checkCancellation, onIncomplete, requireProviders = false)
      .filter { it.type == RECEIVER }
      .flatMap { it.actions }
      .toSet()
  }

  private fun readApplicationManifestProperties(sourcePaths: List<String>, checkCancellation: () -> Unit, onIncomplete: () -> Unit): Map<String, Any> {
    checkCancellation()
    val baseApk = File(sourcePaths.first())
    return runCatching {
      ApplicationReader.getCheckedManifestProperties(baseApk).mapValues { it.value }
    }.getOrElseRecoverable { error ->
      onIncomplete()
      Timber.w(error, "Unable to scan statistic application manifest attributes from %s", baseApk)
      emptyMap()
    }
  }

  private fun readArchiveEntries(
    files: List<File>,
    requestedNames: Set<String>,
    checkCancellation: () -> Unit,
    onIncomplete: () -> Unit
  ): Set<String> {
    val foundNames = mutableSetOf<String>()
    val pendingNames = requestedNames.toMutableSet()
    for (file in files) {
      if (pendingNames.isEmpty()) break
      checkCancellation()
      runCatching {
        ZipFileCompat(file).use { archive ->
          val iterator = pendingNames.iterator()
          while (iterator.hasNext()) {
            checkCancellation()
            val name = iterator.next()
            if (archive.getEntry(name) != null) {
              foundNames += name
              iterator.remove()
            }
          }
        }
      }.getOrElseRecoverable { onIncomplete() }
    }
    return foundNames
  }

  private data class DexMatchCacheKey(
    val version: ArtifactRevision,
    val queries: List<StatisticDexClassQuery>
  )

  private data class ArchiveEntryMatchCacheKey(
    val packageName: String?,
    val version: ArtifactRevision,
    val name: String
  )

  private companion object {
    const val DEX_CACHE_SIZE = 512
    const val ARCHIVE_ENTRY_CACHE_SIZE = 512
    const val MANIFEST_CACHE_SIZE = 128
    const val NATIVE_PROGRESS = 10
    const val ARCHIVE_ENTRY_PROGRESS = 20
    const val MANIFEST_PROGRESS = 30
    const val DEX_PROGRESS = 95
  }
}

private const val DEX_PROGRESS_CLASS_INTERVAL = 64

/** One matcher per DEX. Only group hits survive moving to the next class. */
internal class DexClassMatcher(
  eligible: Map<StatisticArtifactQuery.DexClasses, List<StatisticDexClassQuery>>,
  private val checkCancellation: () -> Unit,
  private val onIncomplete: () -> Unit,
  private val onMatch: (StatisticArtifactQuery.DexClasses) -> Unit
) {
  private class Group(val key: StatisticArtifactQuery.DexClasses, queries: List<StatisticDexClassQuery>) {
    val alternatives = queries.map { Candidate(it, this) }
    var matched = false
  }

  private class Candidate(val query: StatisticDexClassQuery, val group: Group) {
    var stringFound = false
    var methodFound = false

    fun reset() {
      stringFound = query.stringConstants.isEmpty()
      methodFound = query.methodReferences.isEmpty()
    }
  }

  private val groups = eligible.map { (key, queries) -> Group(key, queries) }.toMutableList()
  private val pending = ArrayList<Candidate>()
  private val acceptReference = ::accept
  val complete: Boolean get() = groups.isEmpty()

  fun methodCandidates(dex: BoundedDexFile): BooleanArray? {
    val methods = groups.flatMap { group -> group.alternatives.flatMap { it.query.methodReferences } }
      .groupBy { it.definingClass }
    return dex.methodCandidates(methods.keys, checkCancellation) { owner, reference ->
      val name = reference.name
      methods.getValue(owner).any { it.name == name && matchesParameterTypes(reference.parameterTypes, it.parameterTypes) }
    }
  }

  fun scan(definition: ClassDef, candidates: BooleanArray? = null) {
    // A damaged operand can be reached out of order by the joint scan. Replay only
    // this class in query order so earlier successes and unknowns stay unchanged.
    runCatching {
      pending.clear()
      var descriptor: String? = null
      for (i in groups.indices) {
        val group = groups[i]
        group.matched = false
        for (j in group.alternatives.indices) {
          val candidate = group.alternatives[j]
          val name = candidate.query.name
          if (name != null) {
            val type = descriptor ?: definition.type.also { descriptor = it }
            if (!name.matches(type)) continue
          }
          if (prepare(candidate)) break
        }
      }
      if (pending.isNotEmpty()) scanInstructions(definition, candidates)
    }.getOrElseRecoverable {
      groups.removeAll { group ->
        group.matched = false
        for (candidate in group.alternatives) {
          if (candidate.query.name?.matches(definition.type) == false) continue
          pending.clear()
          if (!prepare(candidate)) scanInstructions(definition, retry = true)
          if (group.matched) break
        }
        if (group.matched) onMatch(group.key)
        group.matched
      }
      return
    }
    groups.removeAll { group ->
      if (group.matched) onMatch(group.key)
      group.matched
    }
  }

  private fun StatisticStringPattern.matches(type: String) = when (operator) {
    StatisticStringOperator.EQUAL -> type == value
    StatisticStringOperator.STARTS_WITH -> type.startsWith(value)
  }

  private fun prepare(candidate: Candidate): Boolean {
    candidate.reset()
    if (candidate.stringFound && candidate.methodFound) {
      candidate.group.matched = true
      return true
    }
    pending.add(candidate)
    return false
  }

  private fun scanInstructions(definition: ClassDef, candidates: BooleanArray? = null, retry: Boolean = false) {
    for (method in definition.methods) {
      checkCancellation()
      val code = method.implementation ?: continue
      if (candidates != null && code is IndexedMethodCode) {
        if (code.visitReferences(candidates, checkCancellation, acceptReference)) return
        continue
      }
      for ((index, instruction) in code.instructions.withIndex()) {
        if (index % DEX_PROGRESS_CLASS_INTERVAL == 0) checkCancellation()
        if (instruction !is ReferenceInstruction) continue
        val reference = runCatching { instruction.reference }.getOrElseRecoverable {
          if (!retry) throw it
          onIncomplete()
          continue
        }
        if (accept(reference)) return
      }
    }
  }

  private fun accept(reference: Reference): Boolean {
    var text: String? = null
    var owner: String? = null
    var name: String? = null
    var i = 0
    while (i < pending.size) {
      val candidate = pending[i]
      val query = candidate.query
      if (!candidate.stringFound && reference is StringReference) {
        val value = text ?: reference.string.also { text = it }
        candidate.stringFound = value in query.stringConstants
      } else if (!candidate.methodFound && reference is MethodReference) {
        val type = owner ?: reference.definingClass.also { owner = it }
        for (j in query.methodReferences.indices) {
          val expected = query.methodReferences[j]
          if (type != expected.definingClass) continue
          val methodName = name ?: reference.name.also { name = it }
          if (methodName == expected.name && matchesParameterTypes(reference.parameterTypes, expected.parameterTypes)) {
            candidate.methodFound = true
            break
          }
        }
      }
      if (candidate.stringFound && candidate.methodFound) {
        candidate.group.matched = true
        // Earlier alternatives still need to finish before accepting this hit.
        // Later alternatives in the same group would have been skipped by any().
        do {
          pending.removeAt(i)
        } while (i < pending.size && pending[i].group === candidate.group)
        if (pending.isEmpty()) return true
      } else {
        i++
      }
    }
    return false
  }
}

internal fun resolveManifestBooleanValue(
  rawValue: Any?,
  resolveResource: (Int) -> Boolean?
): Boolean? {
  return when (rawValue) {
    is Boolean -> rawValue

    is Number -> resolveResource(rawValue.toInt())

    is String -> when (rawValue.lowercase()) {
      "true", "1" -> true
      "false", "0" -> false
      else -> null
    }

    else -> null
  }
}

internal fun matchesParameterTypes(
  actual: List<CharSequence>,
  expected: List<String>?
): Boolean {
  if (expected == null) return true
  if (actual.size != expected.size) return false
  for (index in actual.indices) {
    if (actual[index].toString() != expected[index]) return false
  }
  return true
}
