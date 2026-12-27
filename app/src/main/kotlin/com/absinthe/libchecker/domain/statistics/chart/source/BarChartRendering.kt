package com.absinthe.libchecker.domain.statistics.chart.source

import com.absinthe.libchecker.domain.statistics.chart.model.ChartResult
import com.absinthe.libchecker.utils.UiUtils
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.github.mikephil.charting.charts.BarChart
import com.github.mikephil.charting.data.BarData
import com.github.mikephil.charting.data.BarDataSet
import com.github.mikephil.charting.data.BarEntry
import com.github.mikephil.charting.formatter.IAxisValueFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun BarChart.showBarData(result: ChartResult.Bar) {
  val distribution = result as? ChartResult.Distribution
  val entries: List<BarEntry<*>>
  val axisFormatter: IAxisValueFormatter
  if (distribution != null) {
    val rows = distribution.distributions.takeIf { it.isNotEmpty() } ?: return
    axisFormatter = OsVersionAxisFormatter(rows.map { it.apiLevel })
    entries = rows.mapIndexed { index, row -> BarEntry(index.toFloat(), row.distributionPercentage.toFloat()) }
  } else {
    val groups = result.groups
    axisFormatter = if (groups.firstOrNull()?.apiLevel != null) {
      OsVersionAxisFormatter(groups.map { checkNotNull(it.apiLevel) })
    } else {
      ABILabelAxisFormatter(groups.map { it.label })
    }
    entries = groups.mapIndexed { index, group -> BarEntry(index.toFloat(), group.items.size.toFloat()) }
  }
  val dataSet = BarDataSet(entries, "").apply {
    isDrawIconsEnabled = false
    valueFormatter = if (distribution == null) IntegerFormatter() else PercentageFormatter()
    colors = List(entries.size + 1) { UiUtils.getRandomColor() }
  }
  val barData = BarData(dataSet).apply {
    setValueTextSize(10f)
    setValueTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurface))
  }
  withContext(Dispatchers.Main) {
    xAxis.apply {
      valueFormatter = axisFormatter
      labelCount = entries.size
      isForceLabelsEnabled = false
    }
    if (distribution != null) {
      axisLeft.valueFormatter = PercentageFormatter()
      axisRight.valueFormatter = PercentageFormatter()
    }
    data = barData
    highlightValues(emptyList())
  }
}
