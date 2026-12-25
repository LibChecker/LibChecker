package com.absinthe.libchecker.domain.statistics.chart.source.impl

import android.content.Context
import com.absinthe.libchecker.R
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.statistics.chart.model.ChartSourceItem
import com.absinthe.libchecker.domain.statistics.chart.source.BaseChartDataSource
import com.absinthe.libchecker.domain.statistics.chart.source.IHeavyWork
import com.absinthe.libchecker.domain.statistics.chart.source.showClassifiedPie
import com.absinthe.libchecker.domain.statistics.chart.usecase.PageSize16KBChartData
import com.github.mikephil.charting.charts.PieChart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class PageSize16KBChartDataSource(
  items: List<LCItem>,
  private val buildPageSize16KBChartData: suspend (List<LCItem>, suspend (Int) -> Unit) -> PageSize16KBChartData?
) : BaseChartDataSource<PieChart>(items),
  IHeavyWork {
  override val classifiedMap: HashMap<Int, ChartSourceItem> = HashMap(3)

  override suspend fun fillChartView(chartView: PieChart, onProgressUpdated: (Int) -> Unit) {
    withContext(Dispatchers.Default) {
      val context = chartView.context ?: return@withContext
      val labels = listOf(
        context.resources.getString(R.string.lib_detail_dialog_title_16kb_page_size),
        context.resources.getString(R.string.chart_item_not_support),
        context.resources.getString(R.string.title_statistics_dialog_no_native_libs)
      )
      classifiedMap.clear()
      val chartData = buildPageSize16KBChartData(items) { progress ->
        withContext(Dispatchers.Main) {
          onProgressUpdated(progress)
        }
      } ?: return@withContext

      classifiedMap[SUPPORT_16KB] = ChartSourceItem(R.drawable.ic_16kb_align, false, chartData.support16KB)
      classifiedMap[NOT_SUPPORT_16KB] = ChartSourceItem(R.drawable.ic_16kb_align, true, chartData.notSupport16KB)
      classifiedMap[NO_NATIVE_LIBS] = ChartSourceItem(R.drawable.ic_abi_label_no_libs, true, chartData.noNativeLibs)

      chartView.showClassifiedPie(labels, classifiedMap, lightColors, darkColors)
    }
  }

  override fun getLabelByXValue(context: Context, x: Int): String {
    return when (x) {
      SUPPORT_16KB -> context.getString(R.string.lib_detail_dialog_title_16kb_page_size)
      NOT_SUPPORT_16KB -> context.getString(R.string.chart_item_not_support)
      NO_NATIVE_LIBS -> context.getString(R.string.title_statistics_dialog_no_native_libs)
      else -> ""
    }
  }

  companion object {
    const val SUPPORT_16KB = 0
    const val NOT_SUPPORT_16KB = 1
    const val NO_NATIVE_LIBS = 2

    private val lightColors = intArrayOf(
      android.R.color.system_accent1_200,
      android.R.color.system_accent1_400,
      android.R.color.system_accent1_600
    )
    private val darkColors = intArrayOf(
      android.R.color.system_accent1_500,
      android.R.color.system_accent1_700,
      android.R.color.system_accent1_900
    )
  }
}
