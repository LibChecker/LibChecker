package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.track.usecase.CompareTrackedSnapshotListsUseCase
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class CompareSnapshotDiffsUseCase(
  private val snapshotRepository: SnapshotRepository,
  private val compareTrackedSnapshotLists: CompareTrackedSnapshotListsUseCase,
  private val compareSnapshotWithInstalledApps: CompareSnapshotWithInstalledAppsUseCase
) {
  private var cachedTimestamp: Long? = null

  suspend operator fun invoke(
    previousTimestamp: Long,
    currentTimestamp: Long? = null,
    shouldClearDiff: Boolean = false,
    onProgress: (Int) -> Unit
  ): List<SnapshotDiffItem>? {
    if (currentTimestamp != null) {
      if (shouldClearDiff) SnapshotDiffCache.exclusive { clearCache() }
      return compareTrackedSnapshotLists.byTimestamp(previousTimestamp, currentTimestamp)
    }
    return SnapshotDiffCache.exclusive {
      // The persisted diff table has no baseline column. Only live comparisons use it.
      if (shouldClearDiff || cachedTimestamp != previousTimestamp) {
        clearCache()
        cachedTimestamp = previousTimestamp
      }
      val diffItems = compareSnapshotWithInstalledApps(previousTimestamp, onProgress)
      currentCoroutineContext().ensureActive()
      diffItems
    }
  }

  private suspend fun clearCache() {
    snapshotRepository.deleteAllSnapshotDiffItems()
    cachedTimestamp = null
  }

  suspend fun compareLists(
    previousItems: List<SnapshotItem>,
    currentItems: List<SnapshotItem>
  ): List<SnapshotDiffItem>? {
    return compareTrackedSnapshotLists(previousItems, currentItems)
  }
}
