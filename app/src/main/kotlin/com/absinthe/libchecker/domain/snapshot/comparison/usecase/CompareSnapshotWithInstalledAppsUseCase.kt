package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.database.entity.SnapshotDiffStoringItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotItemFactory
import com.absinthe.libchecker.domain.snapshot.backup.archive.SnapshotArchiveCodec
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonKey
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.utils.JsonUtil
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.getPackageSize
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import com.absinthe.libchecker.utils.fromJson
import com.absinthe.libchecker.utils.processInOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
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

  internal class Plan(
    val baseline: Map<String, SnapshotComparisonKey>,
    val installed: Map<String, PackageInfo>,
    val scanNames: List<String>,
    val tracked: Set<String>,
    val configuration: ByteArray?,
    val populateCache: Boolean
  )

  // Read PackageManager and stat APKs outside the shared lock. Keep the very same
  // inventory for scanning and pruning, including unchanged packages not scanned.
  internal suspend fun prepare(
    previous: Map<String, SnapshotComparisonKey>,
    tracked: List<TrackItem>,
    onlyPackage: String? = null
  ): Plan = withContext(scanDispatcher) {
    val configuration = readConfiguration()
    val installed = if (onlyPackage == null) {
      installedAppRepository.getApplicationMap(true)
    } else {
      installedAppRepository.getFreshApplication(onlyPackage)?.let { mapOf(onlyPackage to it) }.orEmpty()
    }
    val trackedNames = tracked.mapTo(HashSet()) { it.packageName }
    val candidates = if (onlyPackage == null) previous else previous[onlyPackage]?.let { mapOf(onlyPackage to it) }.orEmpty()
    val baseline = candidates.filter { (name, key) ->
      ensureActive()
      val info = installed[name]
      info == null || name in trackedNames || runCatching {
        !matchesSnapshot(info, key)
      }.getOrElseRecoverable {
        Timber.e(it)
        false
      }
    }
    // Added packages follow inventory order; existing ones follow baseline order.
    val scanNames = buildList {
      if (onlyPackage == null) {
        installed.keys.filterNotTo(this, previous::containsKey)
      } else if (onlyPackage in installed && onlyPackage !in previous) {
        add(onlyPackage)
      }
      baseline.keys.filterTo(this, installed::containsKey)
    }
    Plan(baseline, installed, scanNames, trackedNames, configuration, populateCache = onlyPackage == null)
  }

  internal suspend operator fun invoke(
    timestamp: Long,
    plan: Plan,
    previous: List<SnapshotItem>,
    stored: List<SnapshotDiffStoringItem>,
    onProgress: (Int) -> Unit
  ): Result? = coroutineScope {
    val resources = SnapshotResourceRevisions()
    val previousMap = previous.associateBy { it.packageName }
    val storedDiffMap = stored.associateBy { it.packageName }
    val diffList = mutableListOf<SnapshotDiffItem>()
    val pending = mutableListOf<SnapshotDiffStoringItem>()

    for ((packageName, snapshotItem) in previousMap) {
      ensureActive()
      if (packageName !in plan.installed) {
        diffList.add(compareSnapshotItems(snapshotItem, null, plan.tracked)!!)
      }
    }

    val scans = plan.scanNames
    if (scans.isEmpty() && plan.installed.isNotEmpty()) onProgress(100)
    var completed = 0
    processInOrder(scans, scanParallelism, dispatcher = scanDispatcher, prepare = { _, name ->
      runCatching {
        compareInstalledPackage(timestamp, previousMap[name], plan.installed.getValue(name), plan, storedDiffMap[name], resources)
      }.getOrElseRecoverable {
        Timber.e(it)
        null
      }
    }) { result ->
      if (result != null) {
        diffList.add(result.row)
        result.cacheWrite?.let(pending::add)
      }
      onProgress(++completed * 100 / scans.size)
    }
    if (plan.configuration != null && (!plan.configuration.contentEquals(readConfiguration()) || !resources.isCurrent())) {
      return@coroutineScope null
    }
    Result(diffList, pending, plan.installed.keys)
  }

  private fun compareInstalledPackage(
    timestamp: Long,
    previous: SnapshotItem?,
    installed: PackageInfo,
    plan: Plan,
    stored: SnapshotDiffStoringItem?,
    resources: SnapshotResourceRevisions
  ): PackageResult? {
    val tracked = installed.packageName in plan.tracked
    val configuration = plan.configuration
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
      stored.diffContent.fromJson<SnapshotDiffItem>()?.takeIf { it.packageName == installed.packageName && !it.comparisonIncomplete }?.let { return PackageResult(it) }
    }

    val read = snapshotItemFactory.create(packageManager, installed)
    val current = read.item
    val diff = compareSnapshotItems.compareInstalled(previous, read, plan.tracked) ?: return null
    val cacheWrite = if (plan.populateCache && key != null && read.complete && !diff.comparisonIncomplete && revision == installed.snapshotArtifactRevision()) {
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

  private fun matchesSnapshot(info: PackageInfo, snapshot: SnapshotComparisonKey): Boolean = info.getVersionCode() == snapshot.versionCode &&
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
