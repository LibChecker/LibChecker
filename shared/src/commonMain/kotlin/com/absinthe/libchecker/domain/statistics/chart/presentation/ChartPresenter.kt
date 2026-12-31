package com.absinthe.libchecker.domain.statistics.chart.presentation

import com.absinthe.libchecker.domain.app.feature.Features
import com.absinthe.libchecker.domain.statistics.chart.model.ChartGroup
import com.absinthe.libchecker.domain.statistics.chart.model.ChartResult
import com.absinthe.libchecker.domain.statistics.chart.model.LOADING_PROGRESS_INFINITY
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticCalculationKind
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticNativeOperator
import com.absinthe.libchecker.domain.statistics.chart.usecase.BuildDetailedKotlinChartDataUseCase
import com.absinthe.libchecker.domain.statistics.chart.usecase.GetAndroidDistributionUseCase
import com.absinthe.libchecker.domain.statistics.chart.usecase.PackageChartSource
import com.absinthe.libchecker.domain.statistics.chart.usecase.PageSizeChartSource
import com.absinthe.libchecker.domain.statistics.chart.usecase.StatisticAppScanner
import com.absinthe.libchecker.domain.statistics.chart.usecase.abiGroups
import com.absinthe.libchecker.domain.statistics.chart.usecase.alignmentGroups
import com.absinthe.libchecker.domain.statistics.chart.usecase.featureGroups
import com.absinthe.libchecker.domain.statistics.chart.usecase.groups

val ChartRenderRequest.initialProgress: Int
  get() = when (statistic.calculation.nativeOperator) {
    StatisticNativeOperator.ABI, StatisticNativeOperator.KOTLIN -> if (key.useDetailedAbiChart) 0 else LOADING_PROGRESS_INFINITY
    StatisticNativeOperator.PAGE_SIZE_16_KB, null -> 0
    else -> LOADING_PROGRESS_INFINITY
  }

class ChartPresenter(
  private val packages: PackageChartSource,
  private val versions: BuildDetailedKotlinChartDataUseCase,
  private val alignment: PageSizeChartSource,
  private val distribution: GetAndroidDistributionUseCase,
  private val scanner: StatisticAppScanner
) {
  suspend fun compute(labels: ChartLabels, request: ChartRenderRequest, progress: suspend (Int) -> Unit): ChartResult {
    val (key, items, statistic) = request
    val system = key.showSystemApps
    val calculation = statistic.calculation
    suspend fun feature(flag: Int) = labels.featurePie(featureGroups(items, flag, system), flag)

    when (calculation.kind) {
      StatisticCalculationKind.PREDICATE -> {
        val spec = checkNotNull(calculation.predicate)
        val result = scanner.predicate(items, spec, system, progress)
        return labels.matchPie(result, labels.resolve(spec.matchedTitle), labels.resolve(spec.unmatchedTitle), icon = statistic.icon)
      }

      StatisticCalculationKind.FACETS -> {
        val spec = checkNotNull(calculation.facets)
        val result = scanner.facets(items, spec, system, progress)
        val titles = spec.items.associate { it.id to labels.resolve(it.summaryTitle) }
        val chips = result.matchedFacetIds.mapValues { (_, ids) -> ids.mapNotNull(titles::get) }
        return labels.matchPie(result, labels.resolve(spec.matchedTitle), labels.resolve(spec.unmatchedTitle), icon = statistic.icon, chips = chips)
      }

      StatisticCalculationKind.NATIVE -> Unit
    }
    return when (val op = checkNotNull(calculation.nativeOperator)) {
      StatisticNativeOperator.ABI -> if (key.useDetailedAbiChart) {
        ChartResult.Bars(
          packages.groups(items, op, system, progress).map { (abi, apps) ->
            ChartGroup(labels.abi(abi), apps)
          }
        )
      } else {
        labels.abiPie(packages.abiGroups(items, system))
      }

      StatisticNativeOperator.KOTLIN -> if (key.useDetailedAbiChart) {
        ChartResult.Bars(
          versions(items, system, progress).map { group ->
            val label = when (val version = group.version) {
              null -> labels.unknown
              BuildDetailedKotlinChartDataUseCase.UNUSED -> labels.kotlinUnused
              else -> version
            }
            ChartGroup(label, group.items)
          }
        )
      } else {
        feature(Features.KOTLIN_USED)
      }

      StatisticNativeOperator.JETPACK_COMPOSE -> feature(Features.JETPACK_COMPOSE)

      StatisticNativeOperator.APP_BUNDLE -> feature(Features.SPLIT_APKS)

      StatisticNativeOperator.PAGE_SIZE_16_KB -> labels.alignmentPie(alignment.alignmentGroups(items, system, progress))

      StatisticNativeOperator.ANDROID_DISTRIBUTION -> distribution()

      StatisticNativeOperator.TARGET_SDK, StatisticNativeOperator.MIN_SDK, StatisticNativeOperator.COMPILE_SDK -> {
        val label = when (op) {
          StatisticNativeOperator.TARGET_SDK -> "Target SDK"
          StatisticNativeOperator.MIN_SDK -> "Min SDK"
          else -> "Compile SDK"
        }
        ChartResult.Bars(packages.groups(items, op, system).map { (api, apps) -> ChartGroup("$label $api", apps, apiLevel = api) })
      }
    }
  }
}
