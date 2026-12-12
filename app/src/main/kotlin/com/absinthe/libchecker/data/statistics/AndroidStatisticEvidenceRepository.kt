package com.absinthe.libchecker.data.statistics

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.AdaptiveIconDrawable
import android.util.LruCache
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.buildmetadata.visitEvidenceArchives
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDexClassQuery
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDexMethodReference
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticManifestElement
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticStringOperator
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticArtifactQuery
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticEvidenceRepository
import com.absinthe.libchecker.utils.IntentFilterUtils
import com.absinthe.libchecker.utils.apk.ArtifactRevision
import com.absinthe.libchecker.utils.dex.FastDexFileFactory
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.declaredApkPaths
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.manifest.ApplicationReader
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import java.io.File
import kotlinx.coroutines.CancellationException
import timber.log.Timber

class AndroidStatisticEvidenceRepository(
  private val packageManager: PackageManager,
  private val installedAppRepository: InstalledAppRepository
) : StatisticEvidenceRepository {
  private val dexMatchCache = LruCache<DexMatchCacheKey, Boolean>(DEX_CACHE_SIZE)
  private val archiveEntryMatchCache =
    LruCache<ArchiveEntryMatchCacheKey, Boolean>(ARCHIVE_ENTRY_CACHE_SIZE)
  private val manifestActionCache = LruCache<ArtifactRevision, Set<String>>(MANIFEST_CACHE_SIZE)
  private val manifestAttributeCache =
    LruCache<ArtifactRevision, Map<String, Any>>(MANIFEST_CACHE_SIZE)

  override fun matches(packageName: String, query: StatisticArtifactQuery): Boolean {
    return matchesAll(packageName, setOf(query))[query] == true
  }

  override fun matchesAll(
    packageName: String,
    queries: Set<StatisticArtifactQuery>
  ): Map<StatisticArtifactQuery, Boolean> {
    return matchesAll(packageName, queries) {}
  }

  override fun matchesAll(
    packageName: String,
    queries: Set<StatisticArtifactQuery>,
    checkCancellation: () -> Unit
  ): Map<StatisticArtifactQuery, Boolean> {
    checkCancellation()
    if (queries.isEmpty()) return emptyMap()
    val packageEvidenceOnly = queries.all {
      it is StatisticArtifactQuery.RequestedPermissions || it is StatisticArtifactQuery.ApplicationIconTraits
    }
    if (packageEvidenceOnly && queries.any { it is StatisticArtifactQuery.RequestedPermissions }) {
      val info = installedPermissionsInfo(packageName) ?: return queries.associateWith { false }
      return evaluate(AnalysisSource.Installed(info), queries, {}, checkCancellation) { info }
    }
    val packageInfo = installedAppRepository.getPackageInfo(packageName)
      ?: return queries.associateWith { false }
    return evaluate(AnalysisSource.Installed(packageInfo), queries, {}, checkCancellation) {
      installedPermissionsInfo(packageName)
    }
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
    return runCatching {
      checkCancellation()
      onProgress(0)
      val results = LinkedHashMap<StatisticArtifactQuery, Boolean>(queries.size)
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
        }.orEmpty()
        permissionQueries.forEach { query -> results[query] = query.names.any(permissions::contains) }
      }
      checkCancellation()
      val iconQueries = queries.filterIsInstance<StatisticArtifactQuery.ApplicationIconTraits>()
      if (iconQueries.isNotEmpty()) {
        val info = packageInfo.applicationInfo
        val adaptive = info != null && info.icon != 0 && readPackageEvidence(packageInfo.packageName) {
          val icon = if (source is AnalysisSource.Archive) {
            packageManager.getResourcesForApplication(info).getDrawable(info.icon, null)
          } else {
            packageManager.getDrawable(info.packageName, info.icon, info)
          }
          icon is AdaptiveIconDrawable
        } == true
        iconQueries.forEach { query -> results[query] = adaptive && "adaptive" in query.names }
      }
      checkCancellation()

      if (results.size == queries.size) {
        onProgress(100)
        return results
      }
      val version = packageInfo.artifactVersion()
      val nativeQueries = queries.filterIsInstance<StatisticArtifactQuery.NativeLibrary>()
      if (nativeQueries.isNotEmpty()) {
        val libraryNames = if (source is AnalysisSource.Archive) {
          val entries = nativeQueries.associate { query ->
            query.name to NativeLibraryAnalyzer.STRING_ABI_MAP.keys.map { abi -> "lib/$abi/${query.name}" }
          }
          val found = packageInfo.readArchiveEntries(version?.sourcePaths.orEmpty(), entries.values.flatten().toSet(), checkCancellation) {}
          entries.filterValues { names -> names.any(found::contains) }.keys
        } else {
          NativeLibraryAnalyzer.getNativeDirLibs(packageInfo, parseElf = false, checkCancelled = checkCancellation)
            .mapTo(mutableSetOf()) { it.name }
        }
        nativeQueries.forEach { query -> results[query] = query.name in libraryNames }
      }
      checkCancellation()
      onProgress(NATIVE_PROGRESS)

      val archiveQueries = queries.filterIsInstance<StatisticArtifactQuery.ArchiveEntries>()
      if (archiveQueries.isNotEmpty()) {
        if (version == null) {
          archiveQueries.forEach { query -> results[query] = false }
        } else {
          val requestedNames = archiveQueries.flatMapTo(LinkedHashSet(), StatisticArtifactQuery.ArchiveEntries::names)
          val matches = LinkedHashMap<String, Boolean>(requestedNames.size)
          val pendingNames = LinkedHashSet<String>()
          requestedNames.forEach { name ->
            val cached = archiveEntryMatchCache[ArchiveEntryMatchCacheKey(packageInfo.packageName, version, name)]
            if (cached == null) {
              pendingNames += name
            } else {
              matches[name] = cached
            }
          }
          if (pendingNames.isNotEmpty()) {
            var complete = true
            val foundNames = packageInfo.readArchiveEntries(version.sourcePaths, pendingNames, checkCancellation) { complete = false }
            val cacheable = complete && version.isCurrent()
            pendingNames.forEach { name ->
              val matched = name in foundNames
              matches[name] = matched
              if (cacheable) archiveEntryMatchCache.put(ArchiveEntryMatchCacheKey(packageInfo.packageName, version, name), matched)
            }
          }
          archiveQueries.forEach { query ->
            results[query] = query.names.any { name -> matches[name] == true }
          }
        }
      }
      checkCancellation()
      onProgress(ARCHIVE_ENTRY_PROGRESS)

      val manifestQueries = queries.filterIsInstance<StatisticArtifactQuery.ManifestReceiverActions>()
      if (manifestQueries.isNotEmpty()) {
        val actions = version?.let {
          var complete = true
          manifestActionCache[it] ?: readManifestReceiverActions(it.sourcePaths, checkCancellation) { complete = false }
            .also { actions -> if (complete && it.isCurrent()) manifestActionCache.put(it, actions) }
        }.orEmpty()
        manifestQueries.forEach { query ->
          results[query] = query.actions.any(actions::contains)
        }
      }

      val manifestAttributeQueries =
        queries.filterIsInstance<StatisticArtifactQuery.ManifestAttribute>()
      if (manifestAttributeQueries.isNotEmpty()) {
        val properties = version?.let {
          var complete = true
          manifestAttributeCache[it] ?: readApplicationManifestProperties(it.sourcePaths, checkCancellation) { complete = false }
            .also { properties -> if (complete && it.isCurrent()) manifestAttributeCache.put(it, properties) }
        }.orEmpty()
        val resources = packageInfo.applicationInfo?.let { applicationInfo ->
          runCatching { packageManager.getResourcesForApplication(applicationInfo) }
            .onFailure { error ->
              if (error is CancellationException) throw error
              Timber.w(error, "Unable to resolve statistic manifest resources for %s", packageInfo.packageName)
            }
            .getOrNull()
        }
        manifestAttributeQueries.forEach { query ->
          val attribute = query.query
          val rawValue = if (attribute.element == StatisticManifestElement.APPLICATION) {
            properties[attribute.name.substringAfter(':')]
          } else {
            null
          }
          val actual = resolveManifestBooleanValue(rawValue) { resourceId ->
            runCatching { resources?.getBoolean(resourceId) }.getOrNull()
          }
          results[query] = actual != null && actual == attribute.boolean
        }
      }
      checkCancellation()
      onProgress(MANIFEST_PROGRESS)

      val dexQueries = queries.filterIsInstance<StatisticArtifactQuery.DexClasses>()
      if (dexQueries.isNotEmpty()) {
        if (version == null) {
          dexQueries.forEach { query -> results[query] = false }
        } else {
          val pending = mutableListOf<StatisticArtifactQuery.DexClasses>()
          dexQueries.forEach { query ->
            val cached = dexMatchCache[DexMatchCacheKey(version, query.queries)]
            if (cached == null) {
              pending += query
            } else {
              results[query] = cached
            }
          }
          if (pending.isNotEmpty()) {
            var complete = true
            val matches = matchesDexClassGroups(
              onIncomplete = { complete = false },
              sourceFiles = version.sourcePaths.map(::File),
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
              results[query] = matched
              if (cacheable) dexMatchCache.put(DexMatchCacheKey(version, query.queries), matched)
            }
          }
        }
      }
      checkCancellation()
      onProgress(DEX_PROGRESS)

      queries.associateWith { query -> results[query] == true }.also {
        checkCancellation()
        onProgress(100)
      }
    }.getOrElse { error ->
      if (error is CancellationException) throw error
      Timber.e(error)
      checkCancellation()
      onProgress(100)
      queries.associateWith { false }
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

    readableSourceFiles.forEachIndexed sourceLoop@{ fileIndex, sourceFile ->
      if (unmatchedGroups.isEmpty()) {
        checkCancellation()
        onProgress(100)
        return results
      }
      checkCancellation()
      val (container, entryNames) = runCatching {
        val loaded = FastDexFileFactory.loadDexContainer(sourceFile, Opcodes.getDefault(), checkCancellation)
        loaded to loaded.dexEntryNames.toList()
      }.getOrElse { error ->
        if (error is CancellationException) throw error
        onIncomplete()
        Timber.w(error, "Unable to scan statistic DEX evidence from %s", sourceFile)
        reportProgress(fileIndex, 0, 1, 0, 1)
        return@sourceLoop
      }
      if (entryNames.isEmpty()) {
        reportProgress(fileIndex, 0, 1, 0, 1)
        return@sourceLoop
      }
      entryNames.forEachIndexed entryLoop@{ entryIndex, entryName ->
        if (unmatchedGroups.isEmpty()) {
          checkCancellation()
          onProgress(100)
          return results
        }
        checkCancellation()
        runCatching {
          val dexFile = container.getEntry(entryName)?.dexFile
          if (dexFile == null) {
            onIncomplete()
            reportProgress(fileIndex, entryIndex, entryNames.size, 0, 1)
            return@entryLoop
          }
          val stringSection = dexFile.stringSection
          val eligibleQueries = unmatchedGroups.associateWith { group ->
            group.queries.filter { query ->
              checkCancellation()
              query.stringConstants.isEmpty() ||
                query.stringConstants.any { constant -> stringSection.binarySearch(constant) >= 0 }
            }
          }.filterValues { it.isNotEmpty() }
          if (eligibleQueries.isEmpty()) {
            reportProgress(fileIndex, entryIndex, entryNames.size, 0, 1)
            return@entryLoop
          }
          val matchedGroups = mutableSetOf<StatisticArtifactQuery.DexClasses>()
          val classCount = dexFile.classes.size.coerceAtLeast(1)
          for ((classIndex, classDef) in dexFile.classes.withIndex()) {
            if (classIndex % DEX_PROGRESS_CLASS_INTERVAL == 0) checkCancellation()
            eligibleQueries.forEach { (group, queries) ->
              if (group !in matchedGroups && queries.any { query -> classDef.matches(query, checkCancellation, onIncomplete) }) {
                matchedGroups += group
              }
            }
            if (classIndex % DEX_PROGRESS_CLASS_INTERVAL == 0 || classIndex == classCount - 1) {
              reportProgress(fileIndex, entryIndex, entryNames.size, classIndex, classCount)
            }
            if (matchedGroups.size == eligibleQueries.size) break
          }
          reportProgress(fileIndex, entryIndex, entryNames.size, classCount - 1, classCount)
          matchedGroups.forEach { group ->
            results[group] = true
            unmatchedGroups -= group
          }
        }.getOrElse { error ->
          if (error is CancellationException) throw error
          onIncomplete()
          Timber.w(error, "Unable to scan statistic DEX entry %s from %s", entryName, sourceFile)
          reportProgress(fileIndex, entryIndex, entryNames.size, 0, 1)
        }
      }
    }
    onProgress(100)
    return results
  }

  private fun ClassDef.matches(query: StatisticDexClassQuery, checkCancellation: () -> Unit, onIncomplete: () -> Unit): Boolean {
    val nameMatches = query.name?.let { pattern ->
      when (pattern.operator) {
        StatisticStringOperator.EQUAL -> type == pattern.value
        StatisticStringOperator.STARTS_WITH -> type.startsWith(pattern.value)
      }
    } ?: true
    if (!nameMatches) return false
    if (query.stringConstants.isEmpty() && query.methodReferences.isEmpty()) return true

    var stringMatches = query.stringConstants.isEmpty()
    var methodMatches = query.methodReferences.isEmpty()
    methods.forEach { method ->
      checkCancellation()
      method.implementation?.instructions?.forEachIndexed { instructionIndex, instruction ->
        if (instructionIndex % DEX_PROGRESS_CLASS_INTERVAL == 0) checkCancellation()
        val reference = (instruction as? ReferenceInstruction)?.let {
          runCatching { it.reference }.onFailure { error ->
            if (error is CancellationException) throw error
            onIncomplete()
          }.getOrNull()
        } ?: return@forEachIndexed
        when (reference) {
          is StringReference -> {
            if (reference.string in query.stringConstants) stringMatches = true
          }

          is MethodReference -> {
            if (query.methodReferences.any { expected -> reference.matches(expected) }) methodMatches = true
          }
        }
        if (stringMatches && methodMatches) return true
      }
    }
    return false
  }

  private fun MethodReference.matches(expected: StatisticDexMethodReference): Boolean {
    return definingClass == expected.definingClass &&
      name == expected.name &&
      matchesParameterTypes(parameterTypes, expected.parameterTypes)
  }

  private fun readManifestReceiverActions(sourcePaths: List<String>, checkCancellation: () -> Unit, onIncomplete: () -> Unit): Set<String> {
    return IntentFilterUtils.readComponents(sourcePaths, checkCancellation, onIncomplete)
      .filter { it.type == RECEIVER }
      .flatMap { it.actions }
      .toSet()
  }

  private fun readApplicationManifestProperties(sourcePaths: List<String>, checkCancellation: () -> Unit, onIncomplete: () -> Unit): Map<String, Any> {
    checkCancellation()
    val baseApk = File(sourcePaths.first())
    return runCatching {
      ApplicationReader.getManifestProperties(baseApk).mapValues { it.value }
    }.onFailure { error ->
      if (error is CancellationException) throw error
      onIncomplete()
      Timber.w(error, "Unable to scan statistic application manifest attributes from %s", baseApk)
    }.getOrDefault(emptyMap())
  }

  private fun PackageInfo.readArchiveEntries(
    sourcePaths: List<String>,
    requestedNames: Set<String>,
    checkCancellation: () -> Unit,
    onIncomplete: () -> Unit
  ): Set<String> {
    val foundNames = mutableSetOf<String>()
    val pendingNames = requestedNames.toMutableSet()
    visitEvidenceArchives(sourcePaths.map(::File), checkCancellation, onIncomplete, pendingNames::isNotEmpty) { archive ->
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
    return foundNames
  }

  private fun PackageInfo.artifactVersion(): ArtifactRevision? {
    val sourcePaths = declaredApkPaths()
    if (sourcePaths.isEmpty()) return null
    return ArtifactRevision.capture(lastUpdateTime, sourcePaths.map(::File))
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
    const val DEX_PROGRESS_CLASS_INTERVAL = 64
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
