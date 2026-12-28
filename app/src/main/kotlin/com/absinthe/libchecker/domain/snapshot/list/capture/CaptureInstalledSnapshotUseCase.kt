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
import com.absinthe.libchecker.domain.snapshot.hasPayload
import com.absinthe.libchecker.domain.snapshot.hasValidAbi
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
import kotlin.time.Clock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber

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
    val sources = if (currentSnapshotTimestamp > 0L && currentSnapshotTimestamp == previousLocalTimestamp) {
      snapshotRepository.getCaptureSources(currentSnapshotTimestamp)
    } else {
      emptyList()
    }
    // Match the first row by ID even when a package occurs more than once.
    val previousByPackage = sources.asReversed().associateBy { it.summary.packageName }
    val copies = mutableMapOf<Int, Long>()
    var firstBatch = emptyList<SnapshotItem>()
    var count = 0
    var lastProgress = 0

    for (packages in request.appList.chunked(BATCH_SIZE)) {
      currentCoroutineContext().ensureActive()
      val rows = packages.map { packageInfo ->
        currentCoroutineContext().ensureActive()
        val row = runCatching {
          previousByPackage[packageInfo.packageName]?.takeIf { it.summary.isReusableForCapture(packageInfo, it.hasPayload) }?.summary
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
      val fresh = rows.mapIndexedNotNull { index, row ->
        currentCoroutineContext().ensureActive()
        val item = row ?: retryPackage(packages[index].packageName, refreshed)?.item ?: return@mapIndexedNotNull null
        val source = previousByPackage[item.packageName]
        if (item === source?.summary) {
          copies[summaries.size] = source.sourceId
          summaries.add(item.copy(id = null, timeStamp = timestamp))
          return@mapIndexedNotNull null
        }
        // Match the projection used when rebuilding representative apps.
        val fresh = item.copy(id = null, timeStamp = timestamp)
        summaries.add(fresh.copy(nativeLibs = "", services = "", activities = "", receivers = "", providers = "", permissions = "", metadata = ""))
        fresh
      }
      // On a full capture the first batch can be inserted before reading the
      // stage. Bound only the extra strings omitted from the retained summaries.
      if (sources.isEmpty() && count == packages.size) {
        var remaining = MAX_RETAINED_CHARS.toLong()
        firstBatch = fresh.takeWhile {
          remaining -= it.nativeLibs.length.toLong() + it.services.length + it.activities.length +
            it.receivers.length + it.providers.length + it.permissions.length + it.metadata.length
          remaining >= 0
        }
        if (firstBatch.size < fresh.size) stage.append(fresh.subList(firstBatch.size, fresh.size))
      } else if (fresh.isNotEmpty()) {
        stage.append(fresh)
      }
    }

    val threshold = snapshotSettingsRepository.autoRemoveThreshold
    check(summaries.isNotEmpty() || (request.dropPrevious == null && threshold <= 0)) {
      "Refusing to replace snapshot history with an empty scan"
    }
    val previous = when {
      currentSnapshotTimestamp <= 0L -> emptyList()
      currentSnapshotTimestamp == previousLocalTimestamp -> sources.map { it.summary }
      else -> snapshotRepository.getSnapshotSummaries(currentSnapshotTimestamp)
    }
    val topApps = refreshSnapshotRepresentativeApps.forCapture(summaries.sortedBy { it.packageName }, previous)
    val node = TimeStampItem(timestamp, topApps, request.systemProps.toJson())
    SnapshotDiffCache.mutateInputs {
      var readyToCommit = false
      runCatching {
        snapshotRepository.publish(snapshotSelection) {
          check(!snapshotRepository.containsSnapshotTimestamp(timestamp)) { "Snapshot timestamp already exists" }
          if (copies.isEmpty()) {
            if (firstBatch.isNotEmpty()) {
              snapshotRepository.insertSnapshots(firstBatch)
              firstBatch = emptyList()
            }
            stage.publish(BATCH_SIZE, snapshotRepository::insertSnapshots)
          } else {
            publishRows(stage, copies, currentSnapshotTimestamp, timestamp, summaries.size)
          }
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

  // Row IDs encode capture order. Interleave copies with the staged rows while
  // SnapshotWrites pins the source and the publication transaction can roll back.
  private suspend fun publishRows(
    stage: SnapshotCaptureStage,
    copies: Map<Int, Long>,
    previous: Long,
    timestamp: Long,
    expected: Int
  ) {
    var position = 0
    suspend fun copyPending() {
      while (position in copies) {
        currentCoroutineContext().ensureActive()
        // ORDER BY id reproduces the input only for strictly increasing runs.
        // Start another statement on every reorder or repeated package.
        val ids = ArrayList<Long>(BATCH_SIZE)
        while (ids.size < BATCH_SIZE) {
          val id = copies[position] ?: break
          if (ids.isNotEmpty() && id <= ids.last()) break
          ids.add(id)
          position++
        }
        snapshotRepository.copySnapshotRows(previous, ids, timestamp)
      }
    }
    stage.publish(BATCH_SIZE) { batch ->
      var start = 0
      while (start < batch.size) {
        copyPending()
        var end = start
        do {
          end++
          position++
        } while (end < batch.size && position !in copies)
        snapshotRepository.insertSnapshots(batch.subList(start, end))
        start = end
      }
    }
    copyPending()
    check(position == expected) { "Incomplete staged snapshot" }
    if (copies.isNotEmpty()) {
      check(snapshotRepository.snapshotRowCount(timestamp) == expected) { "Missing snapshot source row" }
    }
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
    val timestamp: Long = Clock.System.now().toEpochMilliseconds()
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
    const val MAX_RETAINED_CHARS = 512 * 1024
  }
}

internal fun SnapshotItem.isReusableForCapture(packageInfo: PackageInfo, payloadPresent: Boolean = hasPayload()): Boolean {
  return payloadPresent && hasValidAbi() && (isArchived || hasCompleteStats()) &&
    versionCode == packageInfo.getVersionCode() &&
    isArchived == packageInfo.isArchivedPackage() &&
    installedTime == packageInfo.firstInstallTime &&
    lastUpdatedTime == packageInfo.lastUpdateTime &&
    packageSize == packageInfo.getPackageSize(true)
}
