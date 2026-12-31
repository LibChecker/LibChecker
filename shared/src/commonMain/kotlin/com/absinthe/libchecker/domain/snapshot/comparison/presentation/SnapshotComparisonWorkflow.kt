package com.absinthe.libchecker.domain.snapshot.comparison.presentation

import com.absinthe.libchecker.domain.snapshot.SnapshotComparisonSource
import com.absinthe.libchecker.domain.snapshot.comparison.model.ArchivePreparation
import com.absinthe.libchecker.domain.snapshot.comparison.model.PreparedSnapshotArchive
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonInputs
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonPlan
import com.absinthe.libchecker.domain.snapshot.comparison.model.planSnapshotComparison
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.snapshotPairDiff
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.model.SnapshotRecord
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

class SnapshotComparisonWorkflow(
  private val repository: SnapshotComparisonSource,
  val prepareArchives: suspend (SnapshotComparisonInputs, Int) -> ArchivePreparation
) {
  suspend fun buildPlan(
    inputs: SnapshotComparisonInputs,
    leftArchive: PreparedSnapshotArchive?,
    rightArchive: PreparedSnapshotArchive?
  ): SnapshotComparisonPlan? = planSnapshotComparison(
    inputs.left.timestamp,
    inputs.right.timestamp,
    leftArchive,
    rightArchive
  ) { timestamp, name ->
    withContext(Dispatchers.IO) {
      SnapshotDiffCache.exclusive { repository.getSnapshot(timestamp, name) }
    }
  }

  fun buildPairDiff(left: SnapshotRecord, right: SnapshotRecord): SnapshotDiffItem {
    return snapshotPairDiff(left, right, packageName = "${left.packageName}/${right.packageName}", updateTime = -1)
  }
}
