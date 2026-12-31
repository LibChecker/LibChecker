package com.absinthe.libchecker.data.statistics

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.AdaptiveIconDrawable
import android.util.LruCache
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.app.model.sameInstalledVersion
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDexClassQuery
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticManifestElement
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticStringOperator
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticArtifactQuery
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticEvidenceRepository
import com.absinthe.libchecker.utils.IntentFilterUtils
import com.absinthe.libchecker.utils.apk.ArtifactRevision
import com.absinthe.libchecker.utils.dex.openDexArchive
import com.absinthe.libchecker.utils.dex.visitBufferedDexFiles
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.manifest.ApplicationReader
import io.github.libchecker.kapk.DexClassFilter
import io.github.libchecker.kapk.DexMethodPattern
import io.github.libchecker.kapk.DexScanQuery
import io.github.libchecker.kapk.DexView
import io.github.libchecker.kapk.scan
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
    LruCache<ArtifactRevision, Map<String, Any?>>(MANIFEST_CACHE_SIZE)

  override fun matchesAll(
    item: AppListEntry,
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

    val filters = unmatchedGroups.associateWith { group -> group.queries.map { it.toFilter() } }

    readableSourceFiles.forEachIndexed { fileIndex, sourceFile ->
      checkCancellation()
      if (unmatchedGroups.isEmpty()) {
        onProgress(100)
        return results
      }
      runCatching {
        openDex(sourceFile).use { zip ->
          zip.visitBufferedDexFiles(
            checkCancelled = checkCancellation,
            shouldStop = unmatchedGroups::isEmpty,
            onFailure = { name, error ->
              onIncomplete()
              Timber.w(error, "Unable to scan statistic DEX entry %s from %s", name, sourceFile)
            },
            onEntryFinished = { index, count -> reportProgress(fileIndex, index, count, 0, 1) }
          ) { dex, entryIndex, entryCount ->
            val pending = unmatchedGroups.toList()
            val hits = dex.matchGroups(pending.map { filters.getValue(it) }, checkCancellation, onIncomplete) { index, count ->
              reportProgress(fileIndex, entryIndex, entryCount, index, count)
            }
            for (hit in hits) {
              val group = pending[hit]
              results[group] = true
              unmatchedGroups -= group
            }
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

  private fun readApplicationManifestProperties(sourcePaths: List<String>, checkCancellation: () -> Unit, onIncomplete: () -> Unit): Map<String, Any?> {
    checkCancellation()
    val baseApk = File(sourcePaths.first())
    return runCatching {
      ApplicationReader.getCheckedManifestProperties(baseApk, checkCancellation, onIncomplete)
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

internal fun StatisticDexClassQuery.toFilter() = DexClassFilter(
  owner = name?.takeIf { it.operator == StatisticStringOperator.EQUAL }?.value,
  ownerPrefix = name?.takeIf { it.operator == StatisticStringOperator.STARTS_WITH }?.value,
  strings = stringConstants.toSet(),
  methods = methodReferences.mapTo(mutableSetOf()) { DexMethodPattern(it.definingClass, it.name, it.parameterTypes) }
)

/** Only positive groups survive this view. A partial scan must never cache negative results. */
internal suspend fun DexView.matchGroups(
  filters: List<List<DexClassFilter>>,
  checkCancellation: () -> Unit,
  onIncomplete: () -> Unit,
  progress: (Int, Int) -> Unit
): List<Int> {
  checkCancellation()
  val query = DexScanQuery(filters.indices.associate { it.toString() to filters[it] })
  val result = scan(query, checkCancelled = checkCancellation) { ordinal, count ->
    if (ordinal % DEX_PROGRESS_CLASS_INTERVAL == 0) progress(ordinal, count)
  }
  if (!result.isComplete) onIncomplete()
  return result.valueOrNull()?.matches?.keys.orEmpty().map { it.toInt() }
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
