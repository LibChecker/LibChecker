package com.absinthe.libchecker.data.snapshot

import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.constant.GlobalValues
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.constant.options.SnapshotOptions
import com.absinthe.libchecker.data.app.DisplayPreferences
import com.absinthe.libchecker.domain.snapshot.SnapshotListDisplayOptions
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.utils.SPUtils

class GlobalSnapshotSettingsRepository : SnapshotSettingsRepository {
  override val legacyDetail: Boolean
    get() = SPUtils.getValue(Constants.PREF_LEGACY_SNAPSHOT_DETAIL, false)

  override var options: Int
    get() = GlobalValues.snapshotOptions
    set(value) {
      GlobalValues.snapshotOptions = value
    }

  override var autoRemoveThreshold: Int
    get() = GlobalValues.snapshotAutoRemoveThreshold
    set(value) {
      GlobalValues.snapshotAutoRemoveThreshold = value
    }

  override var keepRule: String
    get() = GlobalValues.snapshotKeep
    set(value) {
      GlobalValues.snapshotKeep = value
    }

  override val listDisplayOptions: SnapshotListDisplayOptions
    get() = SnapshotListDisplayOptions(
      highlightDiffs = (GlobalValues.snapshotOptions and SnapshotOptions.DIFF_HIGHLIGHT) > 0,
      emphasizeDiffs = (GlobalValues.snapshotOptions and SnapshotOptions.DIFF_EMPHASIS) > 0,
      showUpdateTime = (GlobalValues.snapshotOptions and SnapshotOptions.SHOW_UPDATE_TIME) > 0,
      useIecUnits = (GlobalValues.snapshotOptions and SnapshotOptions.USE_IEC_UNITS) != 0,
      tintAbiLabels = (DisplayPreferences.options.value and AdvancedOptions.TINT_ABI_LABEL) > 0
    )
}
