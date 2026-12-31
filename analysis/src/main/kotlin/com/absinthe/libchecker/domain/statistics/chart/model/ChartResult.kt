package com.absinthe.libchecker.domain.statistics.chart.model

import com.absinthe.libchecker.api.bean.AndroidDistribution
import com.absinthe.libchecker.domain.app.list.model.AppListEntry

enum class ChartSymbol { CHART, KOTLIN, COMPOSE, BUNDLE, ABI64, ABI32, NO_LIBS, ALIGNMENT }

enum class ChartPalette { DEFAULT, KOTLIN, COMPOSE, BUNDLE, ABI, ALIGNMENT }

// Group order is also the chart's selection index, including empty slices.
class ChartGroup(
  val label: String,
  val items: List<AppListEntry>,
  val apiLevel: Int? = null,
  val legend: String = label,
  val symbol: ChartSymbol? = null,
  val isGrayIcon: Boolean = false,
  val statisticIcon: StatisticIconSpec? = null,
  val itemChips: Map<String, List<String>> = emptyMap()
)

sealed class ChartResult(val groups: List<ChartGroup>) {
  class Pie(groups: List<ChartGroup>, val palette: ChartPalette, val drawEntryLabels: Boolean = true) : ChartResult(groups)
  sealed class Bar(groups: List<ChartGroup>) : ChartResult(groups)
  class Bars(groups: List<ChartGroup>) : Bar(groups)
  class Distribution(val distributions: List<AndroidDistribution>, val lastUpdateTime: String) : Bar(emptyList())
}
