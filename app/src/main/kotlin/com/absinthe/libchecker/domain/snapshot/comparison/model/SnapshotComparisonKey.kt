package com.absinthe.libchecker.domain.snapshot.comparison.model

// SQLite row IDs are 64-bit, including those imported from a legacy database.
data class SnapshotComparisonKey(
  val id: Long,
  val packageName: String,
  val versionCode: Long,
  val lastUpdatedTime: Long,
  val isArchived: Boolean,
  val packageSize: Long
)
