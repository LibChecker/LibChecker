package com.absinthe.libchecker.domain.statistics.chart.source.impl

import android.content.Context
import com.absinthe.libchecker.R
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.statistics.chart.model.ChartSourceItem
import com.absinthe.libchecker.domain.statistics.chart.source.BaseChartDataSource
import com.absinthe.libchecker.domain.statistics.chart.source.showClassifiedPie
import com.absinthe.libchecker.domain.statistics.chart.usecase.AbiChartData
import com.github.mikephil.charting.charts.PieChart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ABIChartDataSource(
  items: List<LCItem>,
  private val buildAbiChartData: suspend (List<LCItem>) -> AbiChartData?
) : BaseChartDataSource<PieChart>(items) {
  override val classifiedMap: HashMap<Int, ChartSourceItem> = HashMap(3)

  override suspend fun fillChartView(chartView: PieChart, onProgressUpdated: (Int) -> Unit) {
    withContext(Dispatchers.Default) {
      val context = chartView.context ?: return@withContext
      val labels = listOf(
        context.resources.getString(R.string.string_64_bit),
        context.resources.getString(R.string.string_32_bit),
        context.resources.getString(R.string.no_libs)
      )
      classifiedMap.clear()
      val chartData = buildAbiChartData(items) ?: return@withContext

      classifiedMap[IS_64_BIT] = ChartSourceItem(R.drawable.ic_abi_label_64bit, false, chartData.is64Bit)
      classifiedMap[IS_32_BIT] = ChartSourceItem(R.drawable.ic_abi_label_32bit, false, chartData.is32Bit)
      classifiedMap[NO_LIBS] = ChartSourceItem(R.drawable.ic_abi_label_no_libs, false, chartData.noNativeLibs)

      chartView.showClassifiedPie(labels, classifiedMap, lightColors, darkColors)
    }
  }

  override fun getLabelByXValue(context: Context, x: Int): String {
    return when (x) {
      IS_64_BIT -> context.getString(
        R.string.title_statistics_dialog,
        context.getString(R.string.string_64_bit)
      )

      IS_32_BIT -> context.getString(
        R.string.title_statistics_dialog,
        context.getString(R.string.string_32_bit)
      )

      NO_LIBS -> context.getString(R.string.title_statistics_dialog_no_native_libs)

      else -> ""
    }
  }

  companion object {
    const val IS_64_BIT = 0
    const val IS_32_BIT = 1
    const val NO_LIBS = 2

    private val lightColors = intArrayOf(
      android.R.color.system_accent1_200,
      android.R.color.system_accent1_300,
      android.R.color.system_accent1_400
    )
    private val darkColors = intArrayOf(
      android.R.color.system_accent1_700,
      android.R.color.system_accent1_800,
      android.R.color.system_accent1_900
    )
  }
}
