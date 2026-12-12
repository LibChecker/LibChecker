package com.absinthe.libchecker.domain.statistics.chart.usecase

import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticPredicateSpec
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticEvidenceRepository

class BuildPredicateStatisticDataUseCase(
  evidenceRepository: StatisticEvidenceRepository
) {
  private val scanner = StatisticAppScanner(evidenceRepository)

  suspend operator fun invoke(
    request: Request,
    onProgress: suspend (Int) -> Unit = {}
  ): PredicateStatisticData? {
    return scanner.scan(request.items, request.showSystemApps, listOf(request.predicate.toConditionSpec()), onProgress)
  }

  data class Request(
    val items: List<LCItem>,
    val predicate: StatisticPredicateSpec,
    val showSystemApps: Boolean
  )
}

data class PredicateStatisticData(
  val matched: List<LCItem>,
  val unmatched: List<LCItem>,
  val unknown: List<LCItem>
)
