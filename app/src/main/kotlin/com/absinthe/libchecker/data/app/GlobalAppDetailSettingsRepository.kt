package com.absinthe.libchecker.data.app

import android.content.SharedPreferences
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.app.detail.presentation.MODE_SORT_BY_SIZE
import com.absinthe.libchecker.domain.app.repository.AppDetailSettingsRepository
import com.absinthe.libchecker.utils.SPDelegates
import com.absinthe.libchecker.utils.SPUtils

class GlobalAppDetailSettingsRepository(private val preferences: SharedPreferences = SPUtils.sp) : AppDetailSettingsRepository {
  override var longTapShareButtonTip: Boolean by SPDelegates(Constants.PREF_LONG_TAP_SHARE_BUTTON_TIP, false, preferences)

  override val sortMode: Int
    get() = SPUtils.getValue(Constants.PREF_LIB_SORT_MODE, MODE_SORT_BY_SIZE, preferences)

  override val processMode: Boolean
    get() = SPUtils.getValue(Constants.PREF_PROCESS_MODE, false, preferences)

  override fun setSortMode(sortMode: Int) {
    SPUtils.putValue(Constants.PREF_LIB_SORT_MODE, sortMode, preferences)
  }

  override fun setProcessMode(enabled: Boolean) {
    SPUtils.putValue(Constants.PREF_PROCESS_MODE, enabled, preferences)
  }
}
