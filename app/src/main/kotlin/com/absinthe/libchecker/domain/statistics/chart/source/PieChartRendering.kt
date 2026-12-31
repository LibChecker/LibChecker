package com.absinthe.libchecker.domain.statistics.chart.source

import com.absinthe.libchecker.domain.statistics.chart.model.ChartResult
import com.absinthe.libchecker.domain.statistics.chart.ui.pieColors
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.github.mikephil.charting.charts.PieChart
import com.github.mikephil.charting.data.PieData
import com.github.mikephil.charting.data.PieDataSet
import com.github.mikephil.charting.data.PieEntry
import com.github.mikephil.charting.formatter.PercentFormatter
import com.github.mikephil.charting.utils.MPPointF
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun PieChart.showPieData(result: ChartResult.Pie) {
  val entries = result.groups.map { PieEntry(it.items.size.toFloat(), it.legend) }
  val colorOnSurface = context.getColorByAttr(com.google.android.material.R.attr.colorOnSurface)
  // Keep zero-sized categories for selection indices, but an all-zero pie is an empty result.
  val visibleEntries = entries.takeIf { values -> values.any { it.y > 0f } }.orEmpty()
  val dataSet = PieDataSet(visibleEntries, "").apply {
    isDrawIconsEnabled = false
    sliceSpace = 3f
    iconsOffset = MPPointF(0f, 40f)
    selectionShift = 5f
    xValuePosition = PieDataSet.ValuePosition.OUTSIDE_SLICE
    yValuePosition = PieDataSet.ValuePosition.OUTSIDE_SLICE
    valueLinePart2Length = 0.15f
    valueLineColor = colorOnSurface
    colors = context.pieColors(result)
  }
  val pieData = PieData(dataSet).apply {
    setValueFormatter(PercentFormatter())
    setValueTextSize(10f)
    setValueTextColor(colorOnSurface)
  }
  withContext(Dispatchers.Main) {
    isDrawEntryLabelsEnabled = result.drawEntryLabels
    data = pieData
    entryLabelColor = colorOnSurface
    highlightValues(emptyList())
  }
}
