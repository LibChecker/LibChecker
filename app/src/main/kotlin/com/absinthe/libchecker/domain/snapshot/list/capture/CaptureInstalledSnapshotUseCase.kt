package com.absinthe.libchecker.domain.snapshot.list.capture

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotItemFactory
import com.absinthe.libchecker.domain.snapshot.SnapshotRead
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.domain.snapshot.hasCompleteStats
import com.absinthe.libchecker.domain.snapshot.hasRequiredFields
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotHistoryProtection
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDropTarget
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.RefreshSnapshotRepresentativeAppsUseCase
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.getPackageSize
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import com.absinthe.libchecker.utils.toJson
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber

internal class SnapshotHistoryProtected(val reason: SnapshotHistoryProtection) : IllegalStateException("Incomplete statistics cannot replace snapshot history: $reason")

class CaptureInstalledSnapshotUseCase(
  private val packageManager: PackageManager,
  private val snapshotRepository: SnapshotRepository,
  private val installedAppRepository: InstalledAppRepository,
  private val snapshotItemFactory: SnapshotItemFactory,
  private val findMissingPackage: (String) -> PackageInfo?,
  private val snapshotSelection: SnapshotSelection,
  private val snapshotSettingsRepository: SnapshotSettingsRepository,
  private val refreshSnapshotRepresentativeApps: RefreshSnapshotRepresentativeAppsUseCase,
  private val baseline: SnapshotCaptureBaseline,
  private val openStage: () -> SnapshotCaptureStage
) {

  suspend operator fun invoke(
    request: Request,
    onCommitted: (Long) -> Unit = {},
    onProgress: suspend (Progress) -> Unit
  ): Result = baseline.capture(request.timestamp) { previous ->
    snapshotRepository.recoverSelection(snapshotSelection)
    openStage().use { stage -> capture(request, previous, stage, onCommitted, onProgress) }
  }

  private suspend fun capture(
    request: Request,
    previousLocalTimestamp: Long?,
    stage: SnapshotCaptureStage,
    onCommitted: (Long) -> Unit,
    onProgress: suspend (Progress) -> Unit
  ): Result {
    val timestamp = request.timestamp
    require(timestamp > 0)
    check(!snapshotRepository.containsSnapshotTimestamp(timestamp)) { "Snapshot timestamp already exists" }
    val summaries = mutableListOf<SnapshotItem>()

    val total = request.appList.size
    // Share one fresh inventory across all failed batches. Only a confirmed
    // removal may leave a gap in the staged rows.
    val refreshed by lazy(LazyThreadSafetyMode.NONE) {
      installedAppRepository.refreshApplicationMap(request.appList.mapTo(hashSetOf()) { it.packageName })
    }
    val currentSnapshotTimestamp = snapshotSelection.getCurrentTimestamp()
    var count = 0
    var lastProgress = 0
    var limitExceeded = false

    for (packages in request.appList.chunked(BATCH_SIZE)) {
      currentCoroutineContext().ensureActive()
      val previousByPackage = if (currentSnapshotTimestamp == 0L || currentSnapshotTimestamp != previousLocalTimestamp) {
        emptyMap()
      } else {
        snapshotRepository.getSnapshots(
          currentSnapshotTimestamp,
          packages.map { it.packageName }.distinct()
        ).asReversed().associateBy { it.packageName }
      }
      val rows = packages.map { packageInfo ->
        currentCoroutineContext().ensureActive()
        val row = runCatching {
          previousByPackage[packageInfo.packageName]?.takeIf { it.isReusableForCapture(packageInfo) }
            ?: readPackage(packageInfo)?.item
        }.getOrElseRecoverable { failure ->
          Timber.w(failure, "Rechecking failed snapshot input")
          null
        }
        count++
        val currentProgress = if (total == 0) 0 else count * 100 / total
        if (currentProgress > lastProgress) {
          lastProgress = currentProgress
          onProgress(Progress(count, total, currentProgress))
        }

        row
      }

      // Resolve gaps before staging this batch to keep the original package order.
      val complete = rows.mapIndexedNotNull { index, row ->
        currentCoroutineContext().ensureActive()
        val item = row ?: run {
          val retry = retryPackage(packages[index].packageName, refreshed) ?: return@mapIndexedNotNull null
          // Only the final read matters. Do not retain decoded fields between batches.
          if (retry.fields?.stats?.limitExceeded == true) limitExceeded = true
          retry.item
        }
        item.copy(id = null, timeStamp = timestamp)
      }
      stage.append(complete)
      // Match the summary projection used when rebuilding representative apps.
      complete.mapTo(summaries) {
        it.copy(nativeLibs = "", services = "", activities = "", receivers = "", providers = "", permissions = "", metadata = "")
      }
    }

    val threshold = snapshotSettingsRepository.autoRemoveThreshold
    check(summaries.isNotEmpty() || (request.dropPrevious == null && threshold <= 0)) {
      "Refusing to replace snapshot history with an empty scan"
    }
    // Some valid APKs exceed the statistics reader's limits. Their rows can be
    // appended with availability flags, but must not displace existing history.
    if (summaries.any { !it.isArchived && !it.hasCompleteStats() }) {
      val replacing = currentSnapshotTimestamp > 0L && SnapshotWrites.isCurrent(request.dropPrevious, currentSnapshotTimestamp)
      val pruning = threshold > 0 && snapshotRepository.getTimeStamps().size >= threshold
      if (replacing || pruning) {
        throw SnapshotHistoryProtected(SnapshotHistoryProtection(limitExceeded, replacing, pruning))
      }
    }
    val topApps = refreshSnapshotRepresentativeApps.forCapture(summaries.sortedBy { it.packageName }, currentSnapshotTimestamp)
    val node = TimeStampItem(timestamp, topApps, request.systemProps.toJson())
    SnapshotDiffCache.mutateInputs {
      var readyToCommit = false
      runCatching {
        snapshotRepository.publish(snapshotSelection) {
          check(!snapshotRepository.containsSnapshotTimestamp(timestamp)) { "Snapshot timestamp already exists" }
          stage.publish(BATCH_SIZE, snapshotRepository::insertSnapshots)
          snapshotRepository.insertTimeStamp(node)
          if (
            currentSnapshotTimestamp > 0L &&
            snapshotSelection.getCurrentTimestamp() == currentSnapshotTimestamp &&
            SnapshotWrites.isCurrent(request.dropPrevious, currentSnapshotTimestamp)
          ) {
            snapshotRepository.deleteSnapshotsAndTimeStamp(currentSnapshotTimestamp)
          }
          if (threshold > 0) snapshotRepository.retainLatestSnapshots(threshold, keep = timestamp)
          readyToCommit = true
          timestamp
        }
      }.getOrElse { failure ->
        if (failure !is Exception) throw failure
        // Room can commit before cancellation or selection recovery fails. The timestamp
        // was absent inside this transaction and SnapshotWrites still excludes other writers.
        if (readyToCommit) {
          withContext(NonCancellable) {
            if (snapshotRepository.containsSnapshotTimestamp(timestamp)) onCommitted(timestamp)
          }
        }
        throw failure
      }
      onCommitted(timestamp)
    }
    return Result(
      timestamp = timestamp,
      processedCount = count,
      total = total
    )
  }

  private suspend fun retryPackage(name: String, refreshed: Map<String, PackageInfo>): SnapshotRead? {
    val listed = refreshed[name]
    val current = listed ?: findMissingPackage(name) ?: return null
    return runCatching {
      checkNotNull(readPackage(current, allowUnavailableStats = true)) { "Snapshot input still incomplete: $name" }
    }.getOrElseRecoverable { failure ->
      // The shared refresh may have preceded an uninstall in a later batch.
      // Never swallow a read failure for a present package or a failed probe.
      currentCoroutineContext().ensureActive()
      if (listed == null || findMissingPackage(name) != null) throw failure
      null
    }
  }

  private fun readPackage(info: PackageInfo, allowUnavailableStats: Boolean = false): SnapshotRead? {
    if (info.applicationInfo == null && !info.isArchivedPackage()) return null
    return snapshotItemFactory.create(packageManager, info).takeIf { read ->
      read.requiredFieldsComplete && (read.item.isArchived || read.item.hasCompleteStats() || allowUnavailableStats)
    }
  }

  data class Request(
    val appList: List<PackageInfo>,
    val dropPrevious: SnapshotDropTarget?,
    val systemProps: Map<String, String>,
    val timestamp: Long = System.currentTimeMillis()
  )

  data class Progress(
    val count: Int,
    val total: Int,
    val percent: Int
  )

  data class Result(
    val timestamp: Long,
    val processedCount: Int,
    val total: Int
  )

  private companion object {
    const val BATCH_SIZE = 50
  }
}

internal fun SnapshotItem.isReusableForCapture(packageInfo: PackageInfo): Boolean {
  return hasRequiredFields() && (isArchived || hasCompleteStats()) &&
    versionCode == packageInfo.getVersionCode() &&
    isArchived == packageInfo.isArchivedPackage() &&
    installedTime == packageInfo.firstInstallTime &&
    lastUpdatedTime == packageInfo.lastUpdateTime &&
    packageSize == packageInfo.getPackageSize(true)
}
