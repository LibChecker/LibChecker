package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRead
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem

// Preserve the decoded live scan and its completeness flag as a single input.
internal fun CompareSnapshotItemsUseCase.compareInstalled(
  previous: SnapshotItem?,
  read: SnapshotRead?,
  tracked: Set<String>
): SnapshotDiffItem? = invoke(previous, read?.item, tracked, read?.fields, read?.activitiesComplete != false)
