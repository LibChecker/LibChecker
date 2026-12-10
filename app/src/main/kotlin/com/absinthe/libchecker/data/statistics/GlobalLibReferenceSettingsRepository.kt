package com.absinthe.libchecker.data.statistics

import android.content.SharedPreferences
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.constant.options.LibReferenceOptions
import com.absinthe.libchecker.data.app.DisplayPreferences
import com.absinthe.libchecker.domain.settings.repository.AppearanceSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.repository.LibReferenceSettingsRepository
import com.absinthe.libchecker.utils.SPDelegates
import com.absinthe.libchecker.utils.SPUtils
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class GlobalLibReferenceSettingsRepository(private val appearance: AppearanceSettingsRepository, private val preferences: SharedPreferences = SPUtils.sp) : LibReferenceSettingsRepository {
  override val appListDisplayOptions: Int
    get() = DisplayPreferences.options.value

  override val threshold: Int
    get() = DisplayPreferences.threshold.value

  override var options: Int by SPDelegates(Constants.PREF_LIB_REF_OPTIONS, LibReferenceOptions.DEFAULT_OPTIONS, preferences)

  override var pinchHintShown: Boolean by SPDelegates(Constants.PREF_LIB_REF_PINCH_HINT_SHOWN, false, preferences)

  override var treemapEnabled: Boolean by SPDelegates(Constants.PREF_LIB_REF_TREEMAP, false, preferences)

  override val showSystemApps: Boolean
    get() = DisplayPreferences.showSystemApps

  override val colorfulRuleIcon: Boolean
    get() = appearance.colorfulRuleIcon

  override val thresholdValues = DisplayPreferences.threshold.values
  override val showSystemAppsValues = DisplayPreferences.options.values
    .map { it and AdvancedOptions.SHOW_SYSTEM_APPS != 0 }
    .distinctUntilChanged()
  override val colorfulRuleIconValues = appearance.appearanceValues.map { it.colorfulRuleIcon }.distinctUntilChanged()

  override suspend fun setThreshold(threshold: Int) {
    DisplayPreferences.threshold.value = threshold
  }
}
