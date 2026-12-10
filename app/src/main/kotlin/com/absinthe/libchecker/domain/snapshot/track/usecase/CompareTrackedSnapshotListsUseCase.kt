package com.absinthe.libchecker.domain.snapshot.track.usecase

import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotListsUseCase
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class CompareTrackedSnapshotListsUseCase(
  private val repository: SnapshotRepository,
  private val compareSnapshotLists: CompareSnapshotListsUseCase
) {

  suspend fun byTimestamp(
    oldTimestamp: Long,
    newTimestamp: Long
  ): List<SnapshotDiffItem>? {
    while (true) {
      currentCoroutineContext().ensureActive()
      val inputs = SnapshotDiffCache.exclusive {
        val oldItems = repository.getSnapshots(oldTimestamp)
        if (oldItems.isEmpty()) return@exclusive null
        val newItems = repository.getSnapshots(newTimestamp)
        if (newItems.isEmpty()) return@exclusive null
        Inputs(oldItems, newItems, trackedPackages(), SnapshotDiffCache.inputRevisions.value)
      } ?: return null

      val rows = compareSnapshotLists(inputs.oldItems, inputs.newItems, inputs.tracked)
      currentCoroutineContext().ensureActive()
      if (SnapshotDiffCache.exclusive { inputs.revision == SnapshotDiffCache.inputRevisions.value }) return rows
    }
  }

  private data class Inputs(
    val oldItems: List<SnapshotItem>,
    val newItems: List<SnapshotItem>,
    val tracked: Set<String>,
    val revision: Long
  )

  suspend operator fun invoke(
    oldItems: List<SnapshotItem>,
    newItems: List<SnapshotItem>
  ): List<SnapshotDiffItem>? {
    if (oldItems.isEmpty() || newItems.isEmpty()) {
      return null
    }

    val tracked = SnapshotDiffCache.exclusive { trackedPackages() }
    return compareSnapshotLists(oldItems, newItems, tracked)
  }

  private suspend fun trackedPackages() = repository.getTrackItems().mapTo(mutableSetOf()) { it.packageName }
}
