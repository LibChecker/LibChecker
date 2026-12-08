package com.absinthe.libchecker.domain.snapshot.timenode.model

data class SnapshotTimeNodeItem(
  val timestamp: Long,
  val timestampText: String,
  val description: String,
  val topAppPackageNames: List<String>,
  val appCount: Int = 0,
  val isCurrent: Boolean = false,
  val isSelected: Boolean = false,
  val tagColor: Int? = null,
  val historyRevision: String? = null
)
