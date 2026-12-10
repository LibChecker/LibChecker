package com.absinthe.libchecker.data.snapshot

import android.content.SharedPreferences
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.constant.options.SnapshotOptions
import com.absinthe.libchecker.data.app.DisplayPreferences
import com.absinthe.libchecker.domain.snapshot.SnapshotListDisplayOptions
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.utils.SPDelegates
import com.absinthe.libchecker.utils.SPUtils

class GlobalSnapshotSettingsRepository(private val preferences: SharedPreferences = SPUtils.sp) : SnapshotSettingsRepository {
  override val legacyDetail: Boolean
    get() = SPUtils.getValue(Constants.PREF_LEGACY_SNAPSHOT_DETAIL, false, preferences)

  override fun setLegacyDetail(enabled: Boolean) {
    SPUtils.putValue(Constants.PREF_LEGACY_SNAPSHOT_DETAIL, enabled, preferences)
  }

  override var options: Int by SPDelegates(Constants.PREF_SNAPSHOT_OPTIONS, SnapshotOptions.DEFAULT_OPTIONS, preferences)

  override var autoRemoveThreshold: Int by SPDelegates(Constants.PREF_SNAPSHOT_AUTO_REMOVE_THRESHOLD, -1, preferences)

  override var keepRule: String by SPDelegates(Constants.PREF_SNAPSHOT_KEEP, Constants.SNAPSHOT_DEFAULT, preferences)

  override val listDisplayOptions: SnapshotListDisplayOptions
    get() = SnapshotListDisplayOptions(
      highlightDiffs = (options and SnapshotOptions.DIFF_HIGHLIGHT) > 0,
      emphasizeDiffs = (options and SnapshotOptions.DIFF_EMPHASIS) > 0,
      showUpdateTime = (options and SnapshotOptions.SHOW_UPDATE_TIME) > 0,
      useIecUnits = (options and SnapshotOptions.USE_IEC_UNITS) != 0,
      tintAbiLabels = (DisplayPreferences.options.value and AdvancedOptions.TINT_ABI_LABEL) > 0
    )
}
