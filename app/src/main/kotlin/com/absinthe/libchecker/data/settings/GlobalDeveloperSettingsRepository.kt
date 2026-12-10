package com.absinthe.libchecker.data.settings

import android.content.SharedPreferences
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.settings.repository.DeveloperSettingsRepository
import com.absinthe.libchecker.utils.SPDelegates
import com.absinthe.libchecker.utils.SPUtils

class GlobalDeveloperSettingsRepository(private val preferences: SharedPreferences = SPUtils.sp) : DeveloperSettingsRepository {
  override var debugMode: Boolean by SPDelegates(Constants.PREF_DEBUG_MODE, false, preferences)
}
