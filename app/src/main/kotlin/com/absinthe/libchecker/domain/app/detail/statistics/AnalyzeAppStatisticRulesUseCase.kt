package com.absinthe.libchecker.domain.app.detail.statistics

import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticCalculationKind
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticConditionSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDefinition
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticSource
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticCatalogRepository
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticEvidenceRepository
import com.absinthe.libchecker.domain.statistics.chart.usecase.StatisticConditionEvaluator
import com.absinthe.libchecker.domain.statistics.chart.usecase.toConditionSpec
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class AnalyzeAppStatisticRulesUseCase(
  private val catalogRepository: StatisticCatalogRepository,
  private val evidenceRepository: StatisticEvidenceRepository
) {
  private val conditionEvaluator = StatisticConditionEvaluator()

  suspend operator fun invoke(
    source: AnalysisSource,
    onProgress: (Int) -> Unit = {}
  ): List<AppStatisticRuleAnalysis> {
    val coroutineContext = currentCoroutineContext()
    onProgress(0)
    // A metadata-only preview has no package payload. Do not interpret missing evidence as a negative match.
    val definitions = if (source is AnalysisSource.Preview) emptyList() else getSelectedOfficialDefinitions()
    coroutineContext.ensureActive()
    if (definitions.isEmpty()) {
      onProgress(100)
      return emptyList()
    }

    onProgress(CATALOG_PROGRESS)
    val conditions = definitions.map { it.conditions() }
    val targetApi = source.info.applicationInfo?.targetSdkVersion
    val results = conditionEvaluator.evaluateStaged(targetApi, conditions.flatten()) { queries ->
      coroutineContext.ensureActive()
      // Each cost is requested at most once. Reserve most of the progress bar for DEX.
      val stage = conditionEvaluator.cost(queries.first())
      val start = stageProgress[stage]
      val end = stageProgress[stage + 1]
      evidenceRepository.matchesAll(
        source = source,
        queries = queries,
        checkCancellation = coroutineContext::ensureActive,
        onProgress = { progress ->
          coroutineContext.ensureActive()
          onProgress(start + progress * (end - start) / 100)
        }
      )
    }
    var offset = 0
    val analyses = definitions.mapIndexedNotNull { index, definition ->
      coroutineContext.ensureActive()
      val next = offset + conditions[index].size
      val analysis = definition.analyze(results.subList(offset, next))
      offset = next
      val progress = EVIDENCE_PROGRESS +
        (index + 1) * (100 - EVIDENCE_PROGRESS) / definitions.size
      onProgress(progress)
      analysis
    }
    onProgress(100)
    val (matched, unmatched) = analyses.partition(AppStatisticRuleAnalysis::matched)
    return matched + unmatched
  }

  suspend fun hasSelectedRules(): Boolean {
    return getSelectedOfficialDefinitions().isNotEmpty()
  }

  private suspend fun getSelectedOfficialDefinitions(): List<StatisticDefinition> {
    return catalogRepository.getSelectedStatistics()
      .filter { definition -> definition.source == StatisticSource.OFFICIAL }
  }

  private fun StatisticDefinition.analyze(matches: List<Boolean?>): AppStatisticRuleAnalysis? {
    if (matches.isEmpty()) return null
    val facets = calculation.facets?.items.orEmpty()
    val matchedIds = facets.filterIndexed { index, _ -> matches[index] == true }.map { it.id }
    return AppStatisticRuleAnalysis(
      definition = this,
      matched = true in matches,
      matchedFacetIds = matchedIds,
      unknown = true !in matches && null in matches
    )
  }

  private fun StatisticDefinition.conditions(): List<StatisticConditionSpec> {
    return when (calculation.kind) {
      StatisticCalculationKind.PREDICATE -> listOfNotNull(
        calculation.predicate?.toConditionSpec()
      )

      StatisticCalculationKind.FACETS ->
        calculation.facets?.items
          ?.map { facet -> facet.condition }
          .orEmpty()

      StatisticCalculationKind.NATIVE -> emptyList()
    }
  }

  private companion object {
    const val CATALOG_PROGRESS = 5
    const val EVIDENCE_PROGRESS = 90
    val stageProgress = intArrayOf(CATALOG_PROGRESS, 20, 35, EVIDENCE_PROGRESS)
  }
}

data class AppStatisticRuleAnalysis(
  val definition: StatisticDefinition,
  val matched: Boolean,
  val matchedFacetIds: List<String> = emptyList(),
  val unknown: Boolean = false
)
