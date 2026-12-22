package com.absinthe.libchecker.domain.app.detail.presentation.content

import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.rulesbundle.Rule
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

// One matched component snapshot or ABI. Filtering and switching tabs reuse its evidence.
internal class SdkGroupingSource(
  private val catalog: RuleCatalog,
  private val rows: Map<Int, List<LibStringItemChip>>,
  private val infer: (Map<Rule, String>) -> Map<Int, List<LibStringItemChip>> = { rows }
) {
  class Result(val rows: Map<Int, List<LibStringItemChip>>, val otherLabels: Map<Rule, String>)

  private val mutex = Mutex()
  private var result: Result? = null

  suspend fun resolve(type: Int, input: List<LibStringItemChip>): Result? {
    if (rows[type] != input) return null
    return mutex.withLock {
      result?.let { return@withLock it }
      val rules = rows.values.asSequence().flatten().mapNotNull { it.rule }.toSet()
      val collisions = rules.groupBy { it.label }.values.filter { it.size > 1 }.flatten().toSet()
      val otherLabels = runCatching {
        resolveLabels(collisions)
      }.getOrElseRecoverable {
        Timber.w(it)
        null
      } ?: return@withLock null
      Result(infer(otherLabels), otherLabels).also { result = it }
    }
  }

  private suspend fun resolveLabels(rules: Set<Rule>): Map<Rule, String>? {
    if (rules.isEmpty()) return emptyMap()
    // Regex hits carry the input name. Reuse their translation only within the same
    // category and primary label, and never collapse unrelated exact matches.
    val representatives = mutableMapOf<Triple<Int, String, String>, Rule>()
    val queries = rules.associateWith { rule ->
      val regex = rule.regexName
      if (regex.isNullOrBlank()) rule else representatives.getOrPut(Triple(rule.libType, regex, rule.label)) { rule }
    }
    val labels = catalog.alternateLabels(queries.values.toSet())
    return queries.mapValues { (_, representative) -> labels[representative] ?: return null }
  }
}
