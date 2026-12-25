package com.absinthe.libchecker.domain.statistics.chart.presentation

import android.content.Context
import androidx.core.graphics.toColorInt
import com.absinthe.lc.rulesbundle.R as Rules
import com.absinthe.libchecker.R
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.statistics.chart.model.ChartGroup
import com.absinthe.libchecker.domain.statistics.chart.model.ChartResult
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticIconSpec
import com.absinthe.libchecker.domain.statistics.chart.usecase.MatchGroups
import com.absinthe.libchecker.domain.statistics.chart.usecase.PageSize16KBChartData
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libraries.utils.utils.UiUtils
import com.github.mikephil.charting.utils.ColorTemplate

internal fun Context.featurePie(data: MatchGroups, flag: Int): ChartResult.Pie = when (flag) {
  Features.KOTLIN_USED -> matchPie(
    data,
    getString(R.string.string_kotlin_used),
    getString(R.string.string_kotlin_unused),
    Rules.drawable.ic_lib_kotlin,
    listOf("#7E52FF".toColorInt(), "#D9318E".toColorInt())
  )

  Features.JETPACK_COMPOSE -> matchPie(
    data,
    getString(R.string.string_compose_used),
    getString(R.string.string_compose_unused),
    Rules.drawable.ic_lib_jetpack_compose,
    listOf("#37bf6e".toColorInt(), "#073042".toColorInt())
  )

  Features.SPLIT_APKS -> matchPie(
    data,
    getString(R.string.app_bundle),
    getString(R.string.apk),
    R.drawable.ic_aab,
    listOf("#4285f4".toColorInt(), "#3ddc84".toColorInt())
  )

  else -> error("Unknown chart feature $flag")
}

internal fun Context.matchPie(
  data: MatchGroups,
  matched: String,
  unmatched: String,
  iconRes: Int = R.drawable.ic_chart,
  colors: List<Int> = listOf("#3ddc84".toColorInt(), "#073042".toColorInt()),
  icon: StatisticIconSpec? = null,
  chips: Map<String, List<String>> = emptyMap()
): ChartResult.Pie {
  val groups = buildList {
    add(ChartGroup(matched, data.matched, iconRes = iconRes, statisticIcon = icon, itemChips = chips))
    add(ChartGroup(unmatched, data.unmatched, iconRes = iconRes, statisticIcon = icon, isGrayIcon = true))
    if (data.unknown.isNotEmpty()) {
      add(ChartGroup(getString(R.string.unknown), data.unknown, iconRes = iconRes, statisticIcon = icon, isGrayIcon = true))
    }
  }
  return ChartResult.Pie(groups, if (data.unknown.isEmpty()) colors else colors + "#909090".toColorInt(), drawEntryLabels = icon == null)
}

internal fun Context.abiPie(apps: List<List<LCItem>>): ChartResult.Pie {
  fun group(label: Int, index: Int, icon: Int): ChartGroup {
    val legend = getString(label)
    val title = if (index == 2) getString(R.string.title_statistics_dialog_no_native_libs) else getString(R.string.title_statistics_dialog, legend)
    return ChartGroup(title, apps[index], legend = legend, iconRes = icon)
  }
  return ChartResult.Pie(
    listOf(
      group(R.string.string_64_bit, 0, R.drawable.ic_abi_label_64bit),
      group(R.string.string_32_bit, 1, R.drawable.ic_abi_label_32bit),
      group(R.string.no_libs, 2, R.drawable.ic_abi_label_no_libs)
    ),
    accentColors(abi = true)
  )
}

internal fun Context.alignmentPie(data: PageSize16KBChartData) = ChartResult.Pie(
  listOf(
    ChartGroup(getString(R.string.lib_detail_dialog_title_16kb_page_size), data.support16KB, iconRes = R.drawable.ic_16kb_align),
    ChartGroup(getString(R.string.chart_item_not_support), data.notSupport16KB, iconRes = R.drawable.ic_16kb_align, isGrayIcon = true),
    ChartGroup(getString(R.string.title_statistics_dialog_no_native_libs), data.noNativeLibs, iconRes = R.drawable.ic_abi_label_no_libs, isGrayIcon = true)
  ),
  accentColors(abi = false)
)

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
