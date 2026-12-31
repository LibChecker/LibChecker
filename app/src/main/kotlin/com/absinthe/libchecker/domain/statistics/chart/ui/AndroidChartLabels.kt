package com.absinthe.libchecker.domain.statistics.chart.ui

import android.content.Context
import androidx.core.graphics.toColorInt
import com.absinthe.lc.rulesbundle.R as Rules
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.feature.Features
import com.absinthe.libchecker.domain.app.model.PackageInfoFormatter
import com.absinthe.libchecker.domain.statistics.chart.model.ChartGroup
import com.absinthe.libchecker.domain.statistics.chart.model.ChartPalette
import com.absinthe.libchecker.domain.statistics.chart.model.ChartResult
import com.absinthe.libchecker.domain.statistics.chart.model.ChartSymbol
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticTitleSpec
import com.absinthe.libchecker.domain.statistics.chart.presentation.ChartLabels
import com.absinthe.libchecker.ui.statistics.resolve
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.UiUtils
import com.github.mikephil.charting.utils.ColorTemplate

internal class AndroidChartLabels(private val context: Context) : ChartLabels {
  override val unknown get() = context.getString(R.string.unknown)
  override val kotlinUnused get() = context.getString(R.string.string_kotlin_unused)
  override val noNativeLibs get() = context.getString(R.string.title_statistics_dialog_no_native_libs)
  override val aligned get() = context.getString(R.string.lib_detail_dialog_title_16kb_page_size)
  override val notAligned get() = context.getString(R.string.chart_item_not_support)
  override fun resolve(spec: StatisticTitleSpec) = spec.resolve(context)
  override fun abi(abi: Int) = PackageInfoFormatter.getAbiString(context, abi, showExtraInfo = false)
  override fun abiTitle(legend: String) = context.getString(R.string.title_statistics_dialog, legend)

  override fun abiLegend(symbol: ChartSymbol) = context.getString(
    when (symbol) {
      ChartSymbol.ABI64 -> R.string.string_64_bit
      ChartSymbol.ABI32 -> R.string.string_32_bit
      ChartSymbol.NO_LIBS -> R.string.no_libs
      else -> error("Unexpected ABI symbol $symbol")
    }
  )

  override fun featureTitles(flag: Int) = when (flag) {
    Features.KOTLIN_USED -> context.getString(R.string.string_kotlin_used) to kotlinUnused
    Features.JETPACK_COMPOSE -> context.getString(R.string.string_compose_used) to context.getString(R.string.string_compose_unused)
    Features.SPLIT_APKS -> context.getString(R.string.app_bundle) to context.getString(R.string.apk)
    else -> error("Unknown chart feature $flag")
  }
}

internal val ChartGroup.iconRes: Int
  get() = when (symbol) {
    ChartSymbol.KOTLIN -> Rules.drawable.ic_lib_kotlin
    ChartSymbol.COMPOSE -> Rules.drawable.ic_lib_jetpack_compose
    ChartSymbol.BUNDLE -> R.drawable.ic_aab
    ChartSymbol.ABI64 -> R.drawable.ic_abi_label_64bit
    ChartSymbol.ABI32 -> R.drawable.ic_abi_label_32bit
    ChartSymbol.NO_LIBS -> R.drawable.ic_abi_label_no_libs
    ChartSymbol.ALIGNMENT -> R.drawable.ic_16kb_align
    ChartSymbol.CHART -> R.drawable.ic_chart
    null -> 0
  }

internal fun Context.pieColors(result: ChartResult.Pie): List<Int> {
  val colors = when (result.palette) {
    ChartPalette.ABI -> return accentColors(abi = true)
    ChartPalette.ALIGNMENT -> return accentColors(abi = false)
    ChartPalette.KOTLIN -> listOf("#7E52FF".toColorInt(), "#D9318E".toColorInt())
    ChartPalette.COMPOSE -> listOf("#37bf6e".toColorInt(), "#073042".toColorInt())
    ChartPalette.BUNDLE -> listOf("#4285f4".toColorInt(), "#3ddc84".toColorInt())
    ChartPalette.DEFAULT -> listOf("#3ddc84".toColorInt(), "#073042".toColorInt())
  }
  return if (result.groups.size == 3) colors + "#909090".toColorInt() else colors
}

private fun Context.accentColors(abi: Boolean): List<Int> {
  if (!OsUtils.atLeastS()) return ColorTemplate.MATERIAL_COLORS.toList()
  val ids = if (UiUtils.isDarkMode()) {
    if (abi) {
      intArrayOf(android.R.color.system_accent1_700, android.R.color.system_accent1_800, android.R.color.system_accent1_900)
    } else {
      intArrayOf(android.R.color.system_accent1_500, android.R.color.system_accent1_700, android.R.color.system_accent1_900)
    }
  } else {
    if (abi) {
      intArrayOf(android.R.color.system_accent1_200, android.R.color.system_accent1_300, android.R.color.system_accent1_400)
    } else {
      intArrayOf(android.R.color.system_accent1_200, android.R.color.system_accent1_400, android.R.color.system_accent1_600)
    }
  }
  return ids.map(::getColor)
}
