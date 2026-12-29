package com.absinthe.libchecker.domain.app.detail.presentation.content

import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.domain.app.detail.content.NativeSdkScan
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.app.detail.model.groupBySdk
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.utils.apk.ArtifactRevision
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

// One matched component snapshot or ABI. Filtering and switching tabs reuse its evidence.
internal class SdkGroupingSource(
  private val catalog: RuleCatalog,
  private val rows: Map<Int, List<LibStringItemChip>>,
  private val nativeScan: (suspend (suspend () -> Map<RuleInfo, String>?) -> NativeSdkScan.Result?)? = null,
  private val infer: suspend (Map<RuleInfo, String>) -> Result? = { Result(rows, it) }
) {
  class Result(
    val rows: Map<Int, List<LibStringItemChip>>,
    val otherLabels: Map<RuleInfo, String>,
    val revisions: List<ArtifactRevision> = emptyList(),
    val complete: Boolean = true
  ) {
    // The unfiltered projection lives exactly as long as the validated inference.
    val nativeGroups by lazy { rows.getValue(NATIVE).groupBySdk(otherLabels) }
  }

  // File-backed projections check revisions on IO. Start there to avoid an extra dispatcher hop.
  val projectionDispatcher = if (nativeScan != null) Dispatchers.IO else Dispatchers.Default

  private val mutex = Mutex()
  private var result: Result? = null

  suspend fun resolve(type: Int, input: List<LibStringItemChip>): Result? {
    if (rows[type] != input) return null
    return mutex.withLock {
      result?.let { cached ->
        if (cached.revisions.isEmpty() || withContext(Dispatchers.IO) { cached.revisions.all { it.isCurrent() } }) {
          return@withLock cached
        }
        result = null
      }
      val rules = rows.values.asSequence().flatten().mapNotNull { it.rule }.toSet()
      // Native product words are evidence even when only a single rule matched that SDK.
      val needsProducts = type == NATIVE && input.any { it.rule == null }
      val candidates = if (needsProducts) rules else rules.groupBy { it.label }.values.filter { it.size > 1 }.flatten().toSet()
      suspend fun labels() = runCatching {
        resolveLabels(candidates)
      }.getOrElseRecoverable {
        Timber.w(it)
        null
      }

      val inferred = if (nativeScan != null) {
        // ELF dependencies need no labels. Join before interpreting any product or symbol evidence.
        coroutineScope {
          val translations = async { labels() }
          val scan = nativeScan.invoke(translations::await)
          val otherLabels = translations.await() ?: return@coroutineScope null
          when {
            scan == null -> Result(rows, otherLabels, complete = false)
            scan.limited -> Result(rows, otherLabels, scan.revisions, complete = false).also { result = it }
            else -> Result(mapOf(NATIVE to scan.rows), otherLabels, scan.revisions)
          }
        } ?: return@withLock null
      } else {
        val otherLabels = labels() ?: return@withLock null
        infer(otherLabels) ?: return@withLock Result(rows, otherLabels, complete = false)
      }
      inferred.also { if (it.complete) result = it }
    }
  }

  private suspend fun resolveLabels(rules: Set<RuleInfo>): Map<RuleInfo, String>? {
    if (rules.isEmpty()) return emptyMap()
    // Regex hits carry the input name. Reuse their translation only within the same
    // category and primary label, and never collapse unrelated exact matches.
    val representatives = mutableMapOf<Triple<Int, String, String>, RuleInfo>()
    val queries = rules.associateWith { rule ->
      val regex = rule.regexName
      if (regex.isNullOrBlank()) rule else representatives.getOrPut(Triple(rule.libType, regex, rule.label)) { rule }
    }
    val labels = catalog.alternateLabels(queries.values.toSet())
    return queries.mapValues { (_, representative) -> labels[representative] ?: return null }
  }
}
