package com.absinthe.libchecker.domain.statistics.chart.usecase

import com.absinthe.libchecker.domain.statistics.chart.model.StatisticComparisonOperator
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticConditionSpec
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticEvidence
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticPredicateSpec
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticArtifactQuery

internal class StatisticConditionEvaluator {

  /** Resolve cheap facts first, then batch only evidence still needed by unresolved branches. */
  fun evaluateStaged(
    targetApi: Int?,
    conditions: List<StatisticConditionSpec>,
    resolve: (Set<StatisticArtifactQuery>) -> Map<StatisticArtifactQuery, Boolean>
  ): List<Boolean?> {
    // Missing result = indeterminate for this evaluation. Remember the attempt so a
    // failed read can't spin the loop or become a positive match under NOT.
    val known = LinkedHashMap<StatisticArtifactQuery, Boolean?>()
    while (true) {
      val pending = LinkedHashSet<StatisticArtifactQuery>()
      val results = conditions.map { partial(targetApi, it, known, pending) }
      if (pending.isEmpty()) return results
      val stage = pending.minOf(::cost)
      val queries = pending.filterTo(LinkedHashSet()) { cost(it) == stage }
      val resolved = resolve(queries)
      queries.forEach { known[it] = resolved[it] }
    }
  }

  private fun partial(
    targetApi: Int?,
    condition: StatisticConditionSpec,
    known: Map<StatisticArtifactQuery, Boolean?>,
    pending: MutableSet<StatisticArtifactQuery>
  ): Boolean? {
    val children = condition.all ?: condition.any
    if (children != null) {
      val childPending = LinkedHashSet<StatisticArtifactQuery>()
      val isAll = condition.all != null
      var unknown = false
      for (child in children) {
        val result = partial(targetApi, child, known, childPending)
        if (result == !isAll) return !isAll
        if (result == null) unknown = true
      }
      if (!unknown) return isAll
      pending += childPending
      return null
    }
    condition.not?.let { return partial(targetApi, it, known, pending)?.not() }
    if (condition.evidence == StatisticEvidence.TARGET_SDK) {
      return compare(
        actual = targetApi?.toLong() ?: return null,
        expected = checkNotNull(condition.value?.integer),
        operator = checkNotNull(condition.operator)
      )
    }
    val query = condition.artifactQuery()
    if (query !in known) pending += query
    return known[query]
  }

  fun cost(query: StatisticArtifactQuery): Int = when (query) {
    is StatisticArtifactQuery.RequestedPermissions, is StatisticArtifactQuery.ApplicationIconTraits -> 0
    is StatisticArtifactQuery.NativeLibrary, is StatisticArtifactQuery.ArchiveEntries -> 0
    is StatisticArtifactQuery.ManifestReceiverActions, is StatisticArtifactQuery.ManifestAttribute -> 1
    is StatisticArtifactQuery.DexClasses -> 2
  }

  private fun StatisticConditionSpec.artifactQuery(): StatisticArtifactQuery {
    val operand = checkNotNull(value)
    return when (checkNotNull(evidence)) {
      StatisticEvidence.NATIVE_LIBRARY -> StatisticArtifactQuery.NativeLibrary(checkNotNull(operand.string))
      StatisticEvidence.DEX_CLASS -> StatisticArtifactQuery.DexClasses(checkNotNull(operand.dexClasses))
      StatisticEvidence.ARCHIVE_ENTRY -> StatisticArtifactQuery.ArchiveEntries(checkNotNull(operand.strings))
      StatisticEvidence.REQUESTED_PERMISSION -> StatisticArtifactQuery.RequestedPermissions(checkNotNull(operand.strings))
      StatisticEvidence.APPLICATION_ICON_TRAIT -> StatisticArtifactQuery.ApplicationIconTraits(checkNotNull(operand.strings))
      StatisticEvidence.MANIFEST_RECEIVER_ACTION -> StatisticArtifactQuery.ManifestReceiverActions(checkNotNull(operand.strings))
      StatisticEvidence.MANIFEST_ATTRIBUTE -> StatisticArtifactQuery.ManifestAttribute(checkNotNull(operand.manifestAttribute))
      StatisticEvidence.TARGET_SDK -> error("Target SDK is available directly on the app item")
    }
  }

  private fun compare(
    actual: Long,
    expected: Long,
    operator: StatisticComparisonOperator
  ): Boolean {
    return when (operator) {
      StatisticComparisonOperator.EQUAL -> actual == expected
      StatisticComparisonOperator.GREATER_THAN_OR_EQUAL -> actual >= expected
      StatisticComparisonOperator.LESS_THAN_OR_EQUAL -> actual <= expected
      StatisticComparisonOperator.CONTAINS -> false
      StatisticComparisonOperator.CONTAINS_ANY -> false
    }
  }
}

internal fun StatisticPredicateSpec.toConditionSpec(): StatisticConditionSpec {
  return condition ?: StatisticConditionSpec(
    evidence = evidence,
    operator = operator,
    value = value
  )
}
