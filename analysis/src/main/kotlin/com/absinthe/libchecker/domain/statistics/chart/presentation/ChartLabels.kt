package com.absinthe.libchecker.domain.statistics.chart.presentation

import com.absinthe.libchecker.domain.app.feature.Features
import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.statistics.chart.model.ChartGroup
import com.absinthe.libchecker.domain.statistics.chart.model.ChartPalette
import com.absinthe.libchecker.domain.statistics.chart.model.ChartResult
import com.absinthe.libchecker.domain.statistics.chart.model.ChartSymbol
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticIconSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticTitleSpec
import com.absinthe.libchecker.domain.statistics.chart.usecase.AbiGroup
import com.absinthe.libchecker.domain.statistics.chart.usecase.MatchGroups
import com.absinthe.libchecker.domain.statistics.chart.usecase.PageSize16KBChartData

interface ChartLabels {
  val unknown: String
  val kotlinUnused: String
  val noNativeLibs: String
  val aligned: String
  val notAligned: String
  fun resolve(spec: StatisticTitleSpec): String
  fun abi(abi: Int): String
  fun abiLegend(symbol: ChartSymbol): String
  fun abiTitle(legend: String): String
  fun featureTitles(flag: Int): Pair<String, String>
}

internal fun ChartLabels.featurePie(data: MatchGroups, flag: Int): ChartResult.Pie {
  val (matched, unmatched) = featureTitles(flag)
  return when (flag) {
    Features.KOTLIN_USED -> matchPie(data, matched, unmatched, ChartSymbol.KOTLIN, ChartPalette.KOTLIN)
    Features.JETPACK_COMPOSE -> matchPie(data, matched, unmatched, ChartSymbol.COMPOSE, ChartPalette.COMPOSE)
    Features.SPLIT_APKS -> matchPie(data, matched, unmatched, ChartSymbol.BUNDLE, ChartPalette.BUNDLE)
    else -> error("Unknown chart feature $flag")
  }
}

fun ChartLabels.matchPie(
  data: MatchGroups,
  matched: String,
  unmatched: String,
  symbol: ChartSymbol = ChartSymbol.CHART,
  palette: ChartPalette = ChartPalette.DEFAULT,
  icon: StatisticIconSpec? = null,
  chips: Map<String, List<String>> = emptyMap()
): ChartResult.Pie {
  val groups = buildList {
    add(ChartGroup(matched, data.matched, symbol = symbol, statisticIcon = icon, itemChips = chips))
    add(ChartGroup(unmatched, data.unmatched, symbol = symbol, statisticIcon = icon, isGrayIcon = true))
    if (data.unknown.isNotEmpty()) {
      add(ChartGroup(unknown, data.unknown, symbol = symbol, statisticIcon = icon, isGrayIcon = true))
    }
  }
  return ChartResult.Pie(groups, palette, drawEntryLabels = icon == null)
}

internal fun ChartLabels.abiPie(apps: Map<AbiGroup, List<AppListEntry>>): ChartResult.Pie {
  val groups = AbiGroup.entries.map { group ->
    val symbol = when (group) {
      AbiGroup.BIT_64 -> ChartSymbol.ABI64
      AbiGroup.BIT_32 -> ChartSymbol.ABI32
      AbiGroup.NO_LIBS -> ChartSymbol.NO_LIBS
    }
    val legend = abiLegend(symbol)
    val title = if (group == AbiGroup.NO_LIBS) noNativeLibs else abiTitle(legend)
    ChartGroup(title, apps.getValue(group), legend = legend, symbol = symbol)
  }
  return ChartResult.Pie(groups, ChartPalette.ABI)
}

fun ChartLabels.alignmentPie(data: PageSize16KBChartData) = ChartResult.Pie(
  listOf(
    ChartGroup(aligned, data.support16KB, symbol = ChartSymbol.ALIGNMENT),
    ChartGroup(notAligned, data.notSupport16KB, symbol = ChartSymbol.ALIGNMENT, isGrayIcon = true),
    ChartGroup(noNativeLibs, data.noNativeLibs, symbol = ChartSymbol.NO_LIBS, isGrayIcon = true)
  ),
  ChartPalette.ALIGNMENT
)
