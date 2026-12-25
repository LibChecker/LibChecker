package com.absinthe.libchecker.domain.statistics.chart.usecase

import com.absinthe.libchecker.api.bean.AndroidDistribution
import com.absinthe.libchecker.domain.statistics.chart.model.ChartResult
import com.absinthe.libchecker.domain.statistics.chart.repository.AndroidDistributionRepository

internal class GetAndroidDistributionUseCase(
  private val androidDistributionRepository: AndroidDistributionRepository
) {

  suspend operator fun invoke(): ChartResult.Distribution {
    val distributions = androidDistributionRepository.getDistribution().orEmpty()
    return ChartResult.Distribution(
      distributions = distributions,
      lastUpdateTime = distributions.lastUpdateTime
    )
  }

  private val List<AndroidDistribution>.lastUpdateTime: String
    get() = firstOrNull()
      ?.descriptionBlocks
      ?.find { it.title.isEmpty() }
      ?.body
      ?.removePrefix("Last updated: ")
      .orEmpty()
}
