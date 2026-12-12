package com.absinthe.libchecker.domain.statistics.chart.usecase

import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticConditionSpec
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticEvidenceRepository
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class StatisticAppScanner(private val evidence: StatisticEvidenceRepository) {
  private val evaluator = StatisticConditionEvaluator()

  suspend fun scan(
    items: List<LCItem>,
    showSystemApps: Boolean,
    conditions: List<StatisticConditionSpec>,
    onProgress: suspend (Int) -> Unit,
    onMatches: (LCItem, List<Boolean?>) -> Unit = { _, _ -> }
  ): PredicateStatisticData {
    val targets = if (showSystemApps) items else items.filterNot { it.isSystem }
    val matched = mutableListOf<LCItem>()
    val unmatched = mutableListOf<LCItem>()
    val unknown = mutableListOf<LCItem>()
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
    return PredicateStatisticData(matched, unmatched, unknown)
  }
}
