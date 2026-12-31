package com.absinthe.libchecker.domain.snapshot.comparison.model

import com.absinthe.libchecker.domain.snapshot.model.SnapshotRecord

data class SnapshotComparisonLists(
  val left: List<SnapshotRecord>,
  val right: List<SnapshotRecord>
)
