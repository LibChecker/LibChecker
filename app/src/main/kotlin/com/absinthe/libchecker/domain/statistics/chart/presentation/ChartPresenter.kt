package com.absinthe.libchecker.domain.statistics.chart.presentation

import android.content.Context
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.feature.Features
import com.absinthe.libchecker.domain.app.model.PackageInfoFormatter
import com.absinthe.libchecker.domain.statistics.chart.model.ChartGroup
import com.absinthe.libchecker.domain.statistics.chart.model.ChartResult
import com.absinthe.libchecker.domain.statistics.chart.model.LOADING_PROGRESS_INFINITY
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticCalculationKind
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticNativeOperator
import com.absinthe.libchecker.domain.statistics.chart.usecase.BuildDetailedKotlinChartDataUseCase
import com.absinthe.libchecker.domain.statistics.chart.usecase.BuildPageSize16KBChartDataUseCase
import com.absinthe.libchecker.domain.statistics.chart.usecase.GetAndroidDistributionUseCase
import com.absinthe.libchecker.domain.statistics.chart.usecase.PackageChartGroups
import com.absinthe.libchecker.domain.statistics.chart.usecase.StatisticAppScanner
import com.absinthe.libchecker.domain.statistics.chart.usecase.abiGroups
import com.absinthe.libchecker.domain.statistics.chart.usecase.featureGroups
import com.absinthe.libchecker.ui.statistics.resolve
import com.absinthe.libchecker.ui.statistics.summaryTitle

internal val ChartRenderRequest.initialProgress: Int
  get() = when (statistic.calculation.nativeOperator) {
    StatisticNativeOperator.ABI, StatisticNativeOperator.KOTLIN -> if (key.useDetailedAbiChart) 0 else LOADING_PROGRESS_INFINITY
    StatisticNativeOperator.PAGE_SIZE_16_KB, null -> 0
    else -> LOADING_PROGRESS_INFINITY
  }

internal class ChartPresenter(
  private val packages: PackageChartGroups,
  private val versions: BuildDetailedKotlinChartDataUseCase,
  private val alignment: BuildPageSize16KBChartDataUseCase,
  private val distribution: GetAndroidDistributionUseCase,
  private val scanner: StatisticAppScanner
) {
  suspend fun compute(context: Context, request: ChartRenderRequest, progress: suspend (Int) -> Unit): ChartResult {
    val (key, items, statistic) = request
    val system = key.showSystemApps
    val calculation = statistic.calculation
    suspend fun feature(flag: Int) = context.featurePie(featureGroups(items, flag, system), flag)

    when (calculation.kind) {
      StatisticCalculationKind.PREDICATE -> {
        val spec = checkNotNull(calculation.predicate)
        val result = scanner.predicate(items, spec, system, progress)
        return context.matchPie(result, spec.matchedTitle.resolve(context), spec.unmatchedTitle.resolve(context), icon = statistic.icon)
      }

      StatisticCalculationKind.FACETS -> {
        val spec = checkNotNull(calculation.facets)
        val result = scanner.facets(items, spec, system, progress)
        val titles = spec.items.associate { it.id to it.summaryTitle.resolve(context) }
        val chips = result.matchedFacetIds.mapValues { (_, ids) -> ids.mapNotNull(titles::get) }
        return context.matchPie(result, spec.matchedTitle.resolve(context), spec.unmatchedTitle.resolve(context), icon = statistic.icon, chips = chips)
      }

      StatisticCalculationKind.NATIVE -> Unit
    }
    return when (val op = checkNotNull(calculation.nativeOperator)) {
      StatisticNativeOperator.ABI -> if (key.useDetailedAbiChart) {
        ChartResult.Bars(
          packages(items, op, system, progress).map { (abi, apps) ->
            ChartGroup(PackageInfoFormatter.getAbiString(context, abi, showExtraInfo = false), apps)
          }
        )
      } else {
        context.abiPie(abiGroups(items, system))
      }

      StatisticNativeOperator.KOTLIN -> if (key.useDetailedAbiChart) {
        ChartResult.Bars(
          versions(items, system, progress).map { group ->
            val label = when (group.version) {
              null -> context.getString(R.string.unknown)
              BuildDetailedKotlinChartDataUseCase.UNUSED -> context.getString(R.string.string_kotlin_unused)
              else -> group.version
            }
            ChartGroup(label, group.items)
          }
        )
      } else {
        feature(Features.KOTLIN_USED)
      }

      StatisticNativeOperator.JETPACK_COMPOSE -> feature(Features.JETPACK_COMPOSE)

      StatisticNativeOperator.APP_BUNDLE -> feature(Features.SPLIT_APKS)

      StatisticNativeOperator.PAGE_SIZE_16_KB -> context.alignmentPie(alignment(items, system, progress))

      StatisticNativeOperator.ANDROID_DISTRIBUTION -> distribution()

      StatisticNativeOperator.TARGET_SDK, StatisticNativeOperator.MIN_SDK, StatisticNativeOperator.COMPILE_SDK -> {
        val label = when (op) {
          StatisticNativeOperator.TARGET_SDK -> "Target SDK"
          StatisticNativeOperator.MIN_SDK -> "Min SDK"
          else -> "Compile SDK"
        }
        ChartResult.Bars(packages(items, op, system).map { (api, apps) -> ChartGroup("$label $api", apps, apiLevel = api) })
      }
    }
  }
}
