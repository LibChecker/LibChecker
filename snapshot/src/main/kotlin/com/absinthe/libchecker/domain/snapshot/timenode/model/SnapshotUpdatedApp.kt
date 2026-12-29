package com.absinthe.libchecker.domain.snapshot.timenode.model

data class SnapshotUpdatedApp(
  val packageName: String,
  val label: String,
  val lastUpdatedTime: Long,
  val timestamp: Long
)
