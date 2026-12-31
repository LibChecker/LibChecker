package com.absinthe.libchecker.domain.statistics.reference.usecase

import com.absinthe.libchecker.domain.rules.BatchRuleCatalog
import com.absinthe.libchecker.domain.rules.ReferenceRuleCatalog
import com.absinthe.libchecker.domain.rules.ReferenceRuleQuery
import com.absinthe.libchecker.domain.rules.ReferenceRuleResult
import com.absinthe.libchecker.domain.rules.RuleInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class ReferenceMembershipTest {
  @Test fun batchBoundariesKeepMissesDistinctFromRetriesAndCatalogChanges() = runBlocking {
    val index = ReferenceMembership.Builder().apply {
      for (i in 0..256) addReference("lib$i", "one", 1)
      addReference("lib0", "two", 1)
      addReference("lib0", "two", 1)
      addReference("lib0", "one", 2)
    }.build()
    val batches = mutableListOf<List<ReferenceRuleQuery>>()
    var revision = 1
    val catalog = object : ReferenceRuleCatalog, BatchRuleCatalog {
      override suspend fun getReferenceRule(name: String, type: Int, onIncomplete: () -> Unit) = error("Expected batch")

      override suspend fun getReferenceRules(queries: List<ReferenceRuleQuery>): List<ReferenceRuleResult> {
        batches.add(queries)
        return queries.map {
          when {
            it.type == 2 && batches.size <= 2 -> ReferenceRuleResult(null, false)
            it.name != "lib0" && revision == 1 -> ReferenceRuleResult(null, true)
            else -> ReferenceRuleResult(RuleInfo(it.name, it.type, "v$revision"), true)
          }
        }
      }
    }
    suspend fun match(threshold: Int = 1, onlyMisses: Boolean = false) = checkNotNull(index.matchRules(catalog, threshold, onlyMisses) {})
    val first = match()
    assertEquals(listOf(256, 2), batches.map { it.size })
    assertFalse(index.rulesComplete)
    assertEquals(listOf("one", "two"), first.first().referredList.toList())
    assertEquals(256, match(onlyMisses = true).size)
    assertTrue(index.rulesComplete)
    assertEquals(listOf(ReferenceRuleQuery("lib0", 2)), batches.last())
    assertEquals("lib0", match(2).single().libName)
    assertEquals(3, batches.size)
    revision++
    index.invalidateRules()
    assertTrue(match().all { it.rule?.label == "v2" })
    assertEquals("v1", first.first().rule?.label)
  }

  @Test fun deltaPreservesUnchangedMembersAndDropsRemovedPackages() = runBlocking {
    val initial = ReferenceMembership.Builder().apply {
      addReference("lib", "keep", 1)
      addReference("lib", "gone", 1)
      addReference("old", "update", 1)
      retry("retry", 2)
    }.build()
    val next = ReferenceMembership.Builder().apply {
      addReference("lib", "update", 1)
      addReference("lib", "retry", 2)
    }.merge(initial, setOf("gone", "update"), coroutineContext)
    assertEquals(mapOf(1 to listOf("keep", "update"), 2 to listOf("retry")), next.snapshotReferences().associate { it.type to it.packageNames.toList() })
    assertTrue(next.failures.isEmpty())
    assertEquals(setOf("gone", "keep"), initial.snapshotReferences().single { it.name == "lib" }.packageNames)
  }
}
