package com.absinthe.libchecker.domain.statistics.chart.usecase

import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticFacetsSpec
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticEvidenceRepository

class BuildFacetStatisticDataUseCase(
  evidenceRepository: StatisticEvidenceRepository
) {
  private val scanner = StatisticAppScanner(evidenceRepository)

  suspend operator fun invoke(
    request: Request,
    onProgress: suspend (Int) -> Unit = {}
  ): FacetStatisticData? {
    val facets = request.facets.items
    val matchedFacetIds = LinkedHashMap<String, List<String>>()
    val result = scanner.scan(request.items, request.showSystemApps, facets.map { it.condition }, onProgress) { item, matches ->
      matchedFacetIds[item.packageName] = facets.filterIndexed { index, _ -> matches[index] == true }.map { it.id }
    }
    return FacetStatisticData(result.matched, result.unmatched, matchedFacetIds, result.unknown)
  }

  data class Request(
    val items: List<LCItem>,
    val facets: StatisticFacetsSpec,
    val showSystemApps: Boolean
  )
}

data class FacetStatisticData(
  val matched: List<LCItem>,
  val unmatched: List<LCItem>,
  val matchedFacetIds: Map<String, List<String>>,
  val unknown: List<LCItem>
)
