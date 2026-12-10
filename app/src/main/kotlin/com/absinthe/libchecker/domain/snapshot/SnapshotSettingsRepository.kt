package com.absinthe.libchecker.domain.snapshot

interface SnapshotSettingsRepository {
  val legacyDetail: Boolean
  fun setLegacyDetail(enabled: Boolean)
  var options: Int
  var autoRemoveThreshold: Int
  var keepRule: String
  val listDisplayOptions: SnapshotListDisplayOptions
}

data class SnapshotListDisplayOptions(
  val highlightDiffs: Boolean = false,
  val emphasizeDiffs: Boolean = false,
  val showUpdateTime: Boolean = false,
  val tintAbiLabels: Boolean = false,
  val useIecUnits: Boolean = false
)
