package com.absinthe.libchecker.data.statistics

import android.content.SharedPreferences
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.data.app.DisplayPreferences
import com.absinthe.libchecker.domain.statistics.chart.repository.ChartSettingsRepository
import com.absinthe.libchecker.utils.SPDelegates
import com.absinthe.libchecker.utils.SPUtils

class GlobalChartSettingsRepository(private val preferences: SharedPreferences = SPUtils.sp) : ChartSettingsRepository {
  override val appListDisplayOptions: Int
    get() = DisplayPreferences.options.value

  override val showSystemApps: Boolean
    get() = DisplayPreferences.showSystemApps

  override var isDetailedAbiChart: Boolean by SPDelegates(Constants.PREF_DETAILED_ABI_CHART, false, preferences)
}
