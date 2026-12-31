package com.absinthe.libchecker.domain.snapshot.display

data class SnapshotAbiDisplayData(
  val old: SnapshotAbiDisplayItem,
  val new: SnapshotAbiDisplayItem?
)

data class SnapshotAbiDisplayItem(
  val text: String,
  val badgeAbi: Int?,
  val isMultiArch: Boolean
)
