package com.absinthe.libchecker.domain.rules

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class RuleCatalogEvidenceTest {
  private val catalog = object : RuleCatalog {
    override suspend fun getRule(name: String, type: Int, regex: Boolean) = RuleInfo(name, type, name)
    override suspend fun getReferenceRule(name: String, type: Int, onIncomplete: () -> Unit) = error("Unexpected reference lookup")
    override suspend fun getNativeRules(names: Collection<String>, source: NativeRuleEvidence, onIncomplete: () -> Unit) = resolveNativeRules(names, source, onIncomplete) { getRule(it, 0, true) }
  }

  @Test fun companionsAvoidDexReadsAndPartialEvidenceIsRetried() = runBlocking {
    var reads = 0
    var incomplete = false
    val evidence = NativeRuleEvidence { patterns, checkCancelled, onIncomplete ->
      checkCancelled()
      assertEquals(setOf("Lio/flutter/FlutterInjector;"), patterns)
      if (++reads == 1) {
        onIncomplete()
        emptySet()
      } else {
        patterns
      }
    }
    val companion = listOf("libapp.so", "libflutter.so", "libapp.so")
    val results = catalog.getNativeRules(companion, evidence) { error("Unexpected scan") }
    assertEquals(companion.distinct(), results.keys.toList())
    assertEquals("libapp.so", results["libapp.so"]?.label)
    assertEquals(0, reads)
    val single = listOf("libapp.so")
    assertNull(catalog.getNativeRules(single, evidence) { incomplete = true }["libapp.so"])
    assertTrue(incomplete)
    assertEquals("libapp.so", catalog.getNativeRules(single, evidence) { error("Unexpected failure") }["libapp.so"]?.label)
    assertEquals(2, reads)
  }
}
