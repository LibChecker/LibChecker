package com.absinthe.libchecker.domain.snapshot.track.usecase

import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotListsUseCase
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.model.SnapshotRecord
import com.absinthe.libchecker.domain.snapshot.model.rememberDetailSource
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class CompareTrackedSnapshotListsUseCase(
  private val repository: SnapshotRepository,
  private val compareSnapshotLists: CompareSnapshotListsUseCase
) {

  suspend fun byTimestamp(
    oldTimestamp: Long,
    newTimestamp: Long,
    onlyPackage: String? = null
  ): List<SnapshotDiffItem>? {
    while (true) {
      currentCoroutineContext().ensureActive()
      val inputs = SnapshotDiffCache.exclusive {
        val candidates = repository.getComparisonCandidates(oldTimestamp, newTimestamp, onlyPackage) ?: return@exclusive null
        Inputs(candidates.left, candidates.right, trackedPackages(onlyPackage), SnapshotDiffCache.inputRevisions.value)
      } ?: return null

      val rows = compareSnapshotLists(inputs.oldItems, inputs.newItems, inputs.tracked)
      currentCoroutineContext().ensureActive()
      if (SnapshotDiffCache.exclusive { inputs.revision == SnapshotDiffCache.inputRevisions.value }) {
        if (onlyPackage == null) rows.rememberDetailSource(oldTimestamp, newTimestamp, inputs.revision)
        return rows
      }
    }
  }

  private data class Inputs(
    val oldItems: List<SnapshotRecord>,
    val newItems: List<SnapshotRecord>,
    val tracked: Set<String>,
    val revision: Long
  )

  suspend operator fun invoke(
    oldItems: List<SnapshotRecord>,
    newItems: List<SnapshotRecord>
  ): List<SnapshotDiffItem>? {
    if (oldItems.isEmpty() || newItems.isEmpty()) {
      return null
    }

    val tracked = SnapshotDiffCache.exclusive { trackedPackages() }
    return compareSnapshotLists(oldItems, newItems, tracked)
  }

  private suspend fun trackedPackages(onlyPackage: String? = null): Set<String> {
    if (onlyPackage != null) return if (repository.getTrackItem(onlyPackage) == null) emptySet() else setOf(onlyPackage)
    return repository.getTrackItems().mapTo(mutableSetOf()) { it.packageName }
  }
}
