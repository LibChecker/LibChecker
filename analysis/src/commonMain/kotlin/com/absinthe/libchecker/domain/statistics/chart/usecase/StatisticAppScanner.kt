package com.absinthe.libchecker.domain.statistics.chart.usecase

import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticConditionSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticFacetsSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticPredicateSpec
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticAppEvidence
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class StatisticAppScanner(private val evidence: StatisticAppEvidence) {
  private val evaluator = StatisticConditionEvaluator()

  suspend fun predicate(
    items: List<AppListEntry>,
    predicate: StatisticPredicateSpec,
    showSystemApps: Boolean,
    onProgress: suspend (Int) -> Unit = {}
  ) = scan(items, showSystemApps, listOf(predicate.toConditionSpec()), onProgress)

  suspend fun facets(
    items: List<AppListEntry>,
    facets: StatisticFacetsSpec,
    showSystemApps: Boolean,
    onProgress: suspend (Int) -> Unit = {}
  ): MatchGroups {
    val ids = linkedMapOf<String, List<String>>()
    val result = scan(items, showSystemApps, facets.items.map { it.condition }, onProgress) { item, matches ->
      ids[item.packageName] = facets.items.mapIndexedNotNull { index, facet -> facet.id.takeIf { matches[index] == true } }
    }
    return result.copy(matchedFacetIds = ids)
  }

  private suspend fun scan(
    items: List<AppListEntry>,
    showSystemApps: Boolean,
    conditions: List<StatisticConditionSpec>,
    onProgress: suspend (Int) -> Unit,
    onMatches: (AppListEntry, List<Boolean?>) -> Unit = { _, _ -> }
  ): MatchGroups {
    val targets = items.chartTargets(showSystemApps)
    val matched = mutableListOf<AppListEntry>()
    val unmatched = mutableListOf<AppListEntry>()
    val unknown = mutableListOf<AppListEntry>()
    val context = currentCoroutineContext()
    var progress = 0
    targets.forEachIndexed { index, item ->
      context.ensureActive()
      val matches = evaluator.evaluateStaged(item.targetApi.toInt(), conditions) { queries ->
        evidence.matchesAll(item, queries, context::ensureActive)
      }
      if (true in matches) {
        matched += item
        onMatches(item, matches)
      } else if (null in matches) {
        unknown += item
      } else {
        unmatched += item
      }
      // Reserve 100 for publication of the completed chart.
      val nextProgress = (index + 1) * 99 / targets.size
      if (nextProgress > progress) {
        progress = nextProgress
        onProgress(progress)
      }
    }
    return MatchGroups(matched, unmatched, unknown)
  }
}
