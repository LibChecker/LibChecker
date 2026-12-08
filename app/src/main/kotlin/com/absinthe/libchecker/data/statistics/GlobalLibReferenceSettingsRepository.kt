package com.absinthe.libchecker.data.statistics

import com.absinthe.libchecker.constant.GlobalValues
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.data.app.DisplayPreferences
import com.absinthe.libchecker.domain.statistics.reference.repository.LibReferenceSettingsRepository
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class GlobalLibReferenceSettingsRepository : LibReferenceSettingsRepository {
  override val appListDisplayOptions: Int
    get() = DisplayPreferences.options.value

  override val threshold: Int
    get() = DisplayPreferences.threshold.value

  override var options: Int
    get() = GlobalValues.libReferenceOptions
    set(value) {
      GlobalValues.libReferenceOptions = value
    }

  override var pinchHintShown: Boolean
    get() = GlobalValues.libReferencePinchHintShown
    set(value) {
      GlobalValues.libReferencePinchHintShown = value
    }

  override var treemapEnabled: Boolean
    get() = GlobalValues.libReferenceTreemap
    set(value) {
      GlobalValues.libReferenceTreemap = value
    }

  override val showSystemApps: Boolean
    get() = DisplayPreferences.showSystemApps

  override val colorfulRuleIcon: Boolean
    get() = DisplayPreferences.colorfulIcon.value

  override val thresholdValues = DisplayPreferences.threshold.values
  override val showSystemAppsValues = DisplayPreferences.options.values
    .map { it and AdvancedOptions.SHOW_SYSTEM_APPS != 0 }
    .distinctUntilChanged()
  override val colorfulRuleIconValues = DisplayPreferences.colorfulIcon.values

  override suspend fun setThreshold(threshold: Int) {
    DisplayPreferences.threshold.value = threshold
  }
}
