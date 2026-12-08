package com.absinthe.libchecker.data.statistics

import com.absinthe.libchecker.constant.GlobalValues
import com.absinthe.libchecker.data.app.DisplayPreferences
import com.absinthe.libchecker.domain.statistics.chart.repository.ChartSettingsRepository

class GlobalChartSettingsRepository : ChartSettingsRepository {
  override val appListDisplayOptions: Int
    get() = DisplayPreferences.options.value

  override val showSystemApps: Boolean
    get() = DisplayPreferences.showSystemApps

  override var isDetailedAbiChart: Boolean
    get() = GlobalValues.isDetailedAbiChart
    set(value) {
      GlobalValues.isDetailedAbiChart = value
    }
}
