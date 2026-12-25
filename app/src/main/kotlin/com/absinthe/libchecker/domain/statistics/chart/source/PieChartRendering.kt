package com.absinthe.libchecker.domain.statistics.chart.source

import com.absinthe.libchecker.domain.statistics.chart.model.ChartSourceItem
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libraries.utils.utils.UiUtils
import com.github.mikephil.charting.charts.PieChart
import com.github.mikephil.charting.data.PieData
import com.github.mikephil.charting.data.PieDataSet
import com.github.mikephil.charting.data.PieEntry
import com.github.mikephil.charting.formatter.PercentFormatter
import com.github.mikephil.charting.utils.ColorTemplate
import com.github.mikephil.charting.utils.MPPointF
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal suspend fun PieChart.showPieData(
  entries: List<PieEntry<*>>,
  colors: List<Int>,
  drawEntryLabels: Boolean = true
) {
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
    this.colors = colors
  }
  val pieData = PieData(dataSet).apply {
    setValueFormatter(PercentFormatter())
    setValueTextSize(10f)
    setValueTextColor(colorOnSurface)
  }
  withContext(Dispatchers.Main) {
    isDrawEntryLabelsEnabled = drawEntryLabels
    data = pieData
    entryLabelColor = colorOnSurface
    highlightValues(emptyList())
  }
}

internal suspend fun PieChart.showClassifiedPie(
  labels: List<String>,
  groups: Map<Int, ChartSourceItem>,
  lightColors: IntArray,
  darkColors: IntArray
) {
  val entries = labels.mapIndexed { index, label ->
    PieEntry(groups.getValue(index).data.size.toFloat(), label)
  }
  val colors = if (OsUtils.atLeastS()) {
    val palette = if (UiUtils.isDarkMode()) darkColors else lightColors
    palette.map { context.getColor(it) }
  } else {
    ColorTemplate.MATERIAL_COLORS.toList()
  }
  showPieData(entries, colors)
}
