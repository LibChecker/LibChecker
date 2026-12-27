package com.absinthe.libchecker.domain.statistics.chart.model

import androidx.annotation.DrawableRes
import com.absinthe.libchecker.api.bean.AndroidDistribution
import com.absinthe.libchecker.database.entity.LCItem

// Group order is also the chart's selection index, including empty slices.
internal class ChartGroup(
  val label: String,
  val items: List<LCItem>,
  val apiLevel: Int? = null,
  val legend: String = label,
  @DrawableRes val iconRes: Int = 0,
  val isGrayIcon: Boolean = false,
  val statisticIcon: StatisticIconSpec? = null,
  val itemChips: Map<String, List<String>> = emptyMap()
)

internal sealed class ChartResult(val groups: List<ChartGroup>) {
  class Pie(groups: List<ChartGroup>, val colors: List<Int>, val drawEntryLabels: Boolean = true) : ChartResult(groups)
  sealed class Bar(groups: List<ChartGroup>) : ChartResult(groups)
  class Bars(groups: List<ChartGroup>) : Bar(groups)
  class Distribution(val distributions: List<AndroidDistribution>, val lastUpdateTime: String) : Bar(emptyList())
}
