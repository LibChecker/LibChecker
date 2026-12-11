package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import com.absinthe.libchecker.database.entity.SnapshotDiffStoringItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.track.usecase.CompareTrackedSnapshotListsUseCase
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber

class CompareSnapshotDiffsUseCase(
  private val snapshotRepository: SnapshotRepository,
  private val compareTrackedSnapshotLists: CompareTrackedSnapshotListsUseCase,
  private val compareSnapshotWithInstalledApps: CompareSnapshotWithInstalledAppsUseCase
) {
  // An older scan must not evict the cache entries of a newer reader.
  private var latestReader = 0L

  private data class Inputs(
    val revision: Long,
    val reader: Long,
    val previous: List<SnapshotItem>,
    val tracked: List<TrackItem>,
    val stored: List<SnapshotDiffStoringItem>
  )

  suspend operator fun invoke(
    previousTimestamp: Long,
    currentTimestamp: Long? = null,
    shouldClearDiff: Boolean = false,
    onProgress: (Int) -> Unit
  ): List<SnapshotDiffItem>? {
    if (shouldClearDiff) SnapshotDiffCache.invalidateLive { snapshotRepository.deleteAllSnapshotDiffItems() }
    if (currentTimestamp != null) {
      return compareTrackedSnapshotLists.byTimestamp(previousTimestamp, currentTimestamp)
    }

    while (true) {
      currentCoroutineContext().ensureActive()
      val inputs = SnapshotDiffCache.exclusive {
        val previous = snapshotRepository.getSnapshots(previousTimestamp)
        if (previous.isEmpty() || previousTimestamp == 0L) return@exclusive null
        val stored = runCatching { snapshotRepository.getSnapshotDiffs() }.getOrElseRecoverable {
          Timber.w(it, "Failed to read snapshot diff cache")
          emptyList()
        }
        Inputs(SnapshotDiffCache.liveRevision, ++latestReader, previous, snapshotRepository.getTrackItems(), stored)
      } ?: return emptyList()

      currentCoroutineContext().ensureActive()
      val result = compareSnapshotWithInstalledApps(previousTimestamp, inputs.previous, inputs.tracked, inputs.stored, onProgress)
      val current = SnapshotDiffCache.exclusive {
        currentCoroutineContext().ensureActive()
        if (inputs.revision != SnapshotDiffCache.liveRevision) return@exclusive false
        if (inputs.reader == latestReader) {
          runCatching { snapshotRepository.publishSnapshotDiffs(result.pending, result.installedPackages) }.getOrElseRecoverable {
            Timber.w(it, "Failed to write snapshot diff cache")
          }
        }
        currentCoroutineContext().ensureActive()
        true
      }
      if (current) return result.rows
    }
  }

  suspend fun compareLists(
    previousItems: List<SnapshotItem>,
    currentItems: List<SnapshotItem>
  ): List<SnapshotDiffItem>? {
    return compareTrackedSnapshotLists(previousItems, currentItems)
  }
}
