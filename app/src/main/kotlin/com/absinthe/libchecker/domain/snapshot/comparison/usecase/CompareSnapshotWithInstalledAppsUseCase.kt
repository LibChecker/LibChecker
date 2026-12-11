package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.database.entity.SnapshotDiffStoringItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotItemFactory
import com.absinthe.libchecker.domain.snapshot.backup.archive.SnapshotArchiveCodec
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.utils.JsonUtil
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.getPackageSize
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import com.absinthe.libchecker.utils.fromJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import timber.log.Timber

class CompareSnapshotWithInstalledAppsUseCase(
  private val packageManager: PackageManager,
  private val installedAppRepository: InstalledAppRepository,
  private val snapshotItemFactory: SnapshotItemFactory,
  private val compareSnapshotItems: CompareSnapshotItemsUseCase,
  private val codec: SnapshotArchiveCodec,
  private val resourceConfiguration: () -> ByteArray
) {

  internal data class Result(
    val rows: List<SnapshotDiffItem>,
    val pending: List<SnapshotDiffStoringItem>,
    val installedPackages: Set<String>
  )

  private data class PackageResult(val row: SnapshotDiffItem, val cacheWrite: SnapshotDiffStoringItem? = null)

  internal suspend operator fun invoke(
    timestamp: Long,
    previous: List<SnapshotItem>,
    tracked: List<TrackItem>,
    stored: List<SnapshotDiffStoringItem>,
    onProgress: (Int) -> Unit
  ): Result {
    var configuration = readConfiguration()
    while (true) {
      val resources = SnapshotResourceRevisions()
      val result = scan(timestamp, previous, tracked, stored, configuration, resources, onProgress)
      if (configuration == null) return result
      val latest = readConfiguration()
      if (configuration.contentEquals(latest) && resources.isCurrent()) return result
      configuration = latest
    }
  }

  private suspend fun scan(
    timestamp: Long,
    previous: List<SnapshotItem>,
    tracked: List<TrackItem>,
    stored: List<SnapshotDiffStoringItem>,
    configuration: ByteArray?,
    resources: SnapshotResourceRevisions,
    onProgress: (Int) -> Unit
  ): Result = coroutineScope {
    val previousMap = previous.associateBy { it.packageName }
    val trackPackageNames = tracked.mapTo(HashSet()) { it.packageName }
    val storedDiffMap = stored.associateBy { it.packageName }
    val currentMap = installedAppRepository.getApplicationMap(true)
    val diffList = mutableListOf<SnapshotDiffItem>()
    val pending = mutableListOf<SnapshotDiffStoringItem>()

    fun compare(info: PackageInfo, baseline: SnapshotItem?) = async(scanDispatcher) {
      runCatching {
        compareInstalledPackage(timestamp, baseline, info, trackPackageNames, storedDiffMap[info.packageName], configuration, resources)
      }.getOrElseRecoverable {
        Timber.e(it)
        null
      }
    }

    for ((packageName, snapshotItem) in previousMap) {
      ensureActive()
      if (packageName !in currentMap) {
        diffList.add(compareSnapshotItems(snapshotItem, null, trackPackageNames)!!)
      }
    }

    // Preserve the original added-then-existing order, regardless of which scan finishes first.
    val scans = buildList {
      for ((name, info) in currentMap) {
        if (name !in previousMap) add(compare(info, null))
      }
      for ((name, baseline) in previousMap) {
        currentMap[name]?.let { add(compare(it, baseline)) }
      }
    }
    for ((index, scan) in scans.withIndex()) {
      ensureActive()
      scan.await()?.let { result ->
        diffList.add(result.row)
        result.cacheWrite?.let(pending::add)
      }
      onProgress((index + 1) * 100 / scans.size)
    }
    Result(diffList, pending, currentMap.keys)
  }

  private fun compareInstalledPackage(
    timestamp: Long,
    previous: SnapshotItem?,
    installed: PackageInfo,
    trackedNames: Set<String>,
    stored: SnapshotDiffStoringItem?,
    configuration: ByteArray?,
    resources: SnapshotResourceRevisions
  ): PackageResult? {
    val tracked = installed.packageName in trackedNames
    if (previous != null && !tracked && matchesSnapshot(installed, previous)) return null

    val revision = installed.snapshotArtifactRevision()
    val key = if (configuration != null && revision != null) {
      runCatching {
        resources.fingerprint(installed)?.let { liveSnapshotCacheKey(timestamp, previous, installed, tracked, revision, it, codec, configuration) }
      }.getOrElseRecoverable { failure ->
        Timber.w(failure, "Could not fingerprint snapshot inputs")
        null
      }
    } else {
      null
    }
    if (key != null && stored?.inputKey == key) {
      stored.diffContent.fromJson<SnapshotDiffItem>()?.takeIf { it.packageName == installed.packageName }?.let { return PackageResult(it) }
    }

    val read = snapshotItemFactory.create(packageManager, installed)
    val current = read.item
    val diff = compareSnapshotItems.compareInstalled(previous, read, trackedNames) ?: return null
    val complete = read.activitiesComplete && current.abi.toInt() != Constants.ERROR && current.hasDexStats() && current.hasResourceStats()
    val cacheWrite = if (key != null && complete && revision == installed.snapshotArtifactRevision()) {
      JsonUtil.toJson(diff)?.let { json -> SnapshotDiffStoringItem(installed.packageName, installed.lastUpdateTime, current.isArchived, json, key) }
    } else {
      null
    }
    return PackageResult(diff, cacheWrite)
  }

  private fun readConfiguration(): ByteArray? = runCatching(resourceConfiguration).getOrElseRecoverable {
    Timber.w(it, "Could not fingerprint snapshot resource configuration")
    null
  }

  private fun matchesSnapshot(info: PackageInfo, snapshot: SnapshotItem): Boolean = info.getVersionCode() == snapshot.versionCode &&
    info.isArchivedPackage() == snapshot.isArchived &&
    info.lastUpdateTime == snapshot.lastUpdatedTime &&
    info.getPackageSize(true) == snapshot.packageSize

  internal companion object {
    // Concurrent APK scans retain ZIP directories and Binder responses. Keep smaller heaps serial.
    private val runtime = Runtime.getRuntime()
    val scanParallelism = minOf(runtime.availableProcessors(), (runtime.maxMemory() / (128L * 1024 * 1024)).coerceIn(1L, 4L).toInt())
    private val scanDispatcher = Dispatchers.IO.limitedParallelism(scanParallelism)
  }
}
