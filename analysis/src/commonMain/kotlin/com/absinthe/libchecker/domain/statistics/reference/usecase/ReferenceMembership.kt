package com.absinthe.libchecker.domain.statistics.reference.usecase

import com.absinthe.libchecker.domain.rules.BatchRuleCatalog
import com.absinthe.libchecker.domain.rules.ReferenceRuleCatalog
import com.absinthe.libchecker.domain.rules.ReferenceRuleQuery
import com.absinthe.libchecker.domain.rules.ReferenceRuleResult
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceItem
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

private const val REFERENCE_RULE_BATCH_SIZE = 256

// One serialized session owns the match cache. Membership survives rule and language changes.
class ReferenceMembership private constructor(
  private var entries: List<ReferenceEntry>,
  val failures: Map<Int, Set<String>>
) {
  var rulesComplete: Boolean = true
    private set

  fun snapshotReferences() = entries

  fun invalidateRules() {
    entries.forEach { it.matched = null }
  }

  fun clear() {
    entries = emptyList()
  }

  suspend fun matchRules(
    ruleCatalog: ReferenceRuleCatalog,
    threshold: Int,
    onlyNotMarked: Boolean,
    onProgress: (Int) -> Unit
  ): List<LibReferenceItem>? {
    currentCoroutineContext().ensureActive()
    val references = snapshotReferences()
    val refList = mutableListOf<LibReferenceItem>()
    rulesComplete = true
    val progress = ReferenceProgress(references.size, onProgress)
    progress.start()

    var batchStart = 0
    while (batchStart < references.size) {
      if (!currentCoroutineContext().isActive) {
        return null
      }
      val batchEnd = minOf(batchStart + REFERENCE_RULE_BATCH_SIZE, references.size)
      var pending: ArrayList<ReferenceRuleQuery>? = null
      for (offset in batchStart until batchEnd) {
        val entry = references[offset]
        if (entry.matched == null && entry.packageNames.size >= threshold && entry.name.isNotBlank()) {
          if (pending == null) pending = ArrayList(batchEnd - batchStart)
          pending.add(ReferenceRuleQuery(entry.name, entry.type))
        }
      }
      val resolved = when {
        pending == null -> emptyList()

        ruleCatalog is BatchRuleCatalog -> ruleCatalog.getReferenceRules(pending)

        else -> pending.map { query ->
          var complete = true
          val rule = ruleCatalog.getReferenceRule(query.name, query.type) { complete = false }
          ReferenceRuleResult(rule, complete)
        }
      }
      check(resolved.size == pending.orEmpty().size) { "Incomplete reference rule batch" }
      var resolvedIndex = 0
      for (offset in batchStart until batchEnd) {
        val entry = references[offset]
        val libName = entry.name
        val referredList = entry.packageNames
        val type = entry.type
        if (referredList.size >= threshold && libName.isNotBlank()) {
          val item = entry.matched ?: run {
            val result = resolved[resolvedIndex++]
            val next = LibReferenceItem(libName, result.rule, referredList, type)
            if (result.complete) entry.matched = next else rulesComplete = false
            next
          }
          if (!onlyNotMarked || item.rule == null) {
            refList.add(item)
          }
        }
        progress.advance()
      }
      batchStart = batchEnd
    }

    return refList
  }

  class Builder {
    private val references = HashMap<Int, HashMap<String, ArrayList<String>>>()
    private val failures = mutableMapOf<Int, MutableSet<String>>()

    fun retry(name: String, type: Int) {
      failures.getOrPut(type) { hashSetOf() }.add(name)
    }

    fun addReference(reference: String, packageName: String, type: Int) {
      val byName = references.getOrPut(type) { HashMap() }
      byName.getOrPut(reference) { ArrayList() }.add(packageName)
    }

    fun build(): ReferenceMembership = finish(ArrayList(references.values.sumOf { it.size }))

    // Keep the delta local to this refresh. No reverse map or previous index is
    // retained once the new list of entry references has been published.
    fun merge(previous: ReferenceMembership, replaced: Set<String>, context: CoroutineContext): ReferenceMembership {
      val old = previous.snapshotReferences()
      val entries = ArrayList<ReferenceEntry>(old.size)
      val changes = HashMap<Int, MembershipChanges>()
      for (entry in old) {
        context.ensureActive()
        val delta = changes.getOrPut(entry.type) {
          val retry = previous.failures[entry.type]
          MembershipChanges(if (retry == null) replaced else replaced + retry, references[entry.type])
        }
        delta.applyTo(entry)?.let(entries::add)
      }
      return finish(entries).also { context.ensureActive() }
    }

    private class MembershipChanges(
      private val replaced: Set<String>,
      private val incoming: MutableMap<String, ArrayList<String>>?
    ) {
      private val single = replaced.singleOrNull()

      fun applyTo(entry: ReferenceEntry): ReferenceEntry? {
        if (replaced.isEmpty()) return entry
        val additions = incoming?.remove(entry.name)
        val members = entry.packageNames
        if (single != null) {
          // A replacement often reports exactly the same references as before.
          if ((single in members) == (additions != null)) return entry
        } else if (additions == null && members.none { it in replaced }) {
          return entry
        }

        val updated = ArrayList<String>(members.size + additions.orEmpty().size)
        for (member in members) if (member !in replaced) updated.add(member)
        updated.addAll(additions.orEmpty())
        val packages = compactPackageNames(updated) ?: return null
        if (packages == members) return entry
        return ReferenceEntry(entry.name, packages, entry.type).also {
          // Rules are keyed by type and name. Catalog invalidation still clears
          // every match, including a cached miss, before the next match pass.
          it.matched = entry.matched?.copy(referredList = packages)
        }
      }
    }

    private fun finish(entries: ArrayList<ReferenceEntry>): ReferenceMembership {
      for ((type, byName) in references) {
        for ((name, packageNames) in byName) {
          compactPackageNames(packageNames)?.let { entries.add(ReferenceEntry(name, it, type)) }
        }
      }
      // Membership determines the entire display order. Sort once per revision,
      // even when the catalog, language or threshold changes repeatedly.
      entries.sortWith { a, b ->
        val count = b.packageNames.size.compareTo(a.packageNames.size)
        if (count != 0) {
          count
        } else if (a.type != b.type) {
          a.type.compareTo(b.type)
        } else {
          a.name.compareTo(b.name)
        }
      }
      return ReferenceMembership(entries, failures)
    }
  }

  // Each index belongs to one serialized computation session. A matched item also
  // records a successful lookup with no rule, so toggling filters needs no lookup.
  class ReferenceEntry internal constructor(
    val name: String,
    val packageNames: Set<String>,
    val type: Int
  ) {
    internal var matched: LibReferenceItem? = null
  }
}

class ReferenceProgress(private val total: Int, private val publish: (Int) -> Unit) {
  private var completed = 0
  private var last = 0

  fun start() {
    if (total > 0) publish(0)
  }

  fun advance() {
    completed++
    val percent = if (completed == total) 100 else ((completed * 100L + total - 1) / total).toInt().coerceAtMost(99)
    if (percent != last) {
      last = percent
      publish(percent)
    }
  }
}

// Sorted membership preserves the previous TreeSet iteration order and the
// first-four preview. Immutable arrays avoid one tree node per package reference.
private class SortedPackageSet(private val names: Array<String>) : AbstractSet<String>() {
  override val size: Int get() = names.size

  override fun contains(element: String): Boolean = names.asList().binarySearch(element) >= 0

  override fun iterator(): Iterator<String> = names.iterator()

  override fun equals(other: Any?): Boolean {
    if (this === other) return true
    if (other is SortedPackageSet) return names.contentEquals(other.names)
    return other is Set<*> && other.size == size && other.containsAll(this)
  }
}

private fun compactPackageNames(names: Collection<String>): Set<String>? {
  if (names.isEmpty()) return null
  val sorted = ArrayList(names).toTypedArray()
  sorted.sort()
  var unique = 1
  for (index in 1 until sorted.size) {
    if (sorted[index] != sorted[unique - 1]) sorted[unique++] = sorted[index]
  }
  if (unique == 1) return setOf(sorted[0])
  return SortedPackageSet(if (unique == sorted.size) sorted else sorted.copyOfRange(0, unique))
}
