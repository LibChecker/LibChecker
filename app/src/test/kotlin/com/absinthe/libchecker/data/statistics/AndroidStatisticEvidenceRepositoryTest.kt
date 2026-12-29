package com.absinthe.libchecker.data.statistics

import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDexClassQuery
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDexMethodReference
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticStringOperator
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticStringPattern
import com.absinthe.libchecker.fixtures.callsDex
import com.absinthe.libchecker.fixtures.littleEndian
import io.github.libchecker.kapk.Dex
import io.github.libchecker.kapk.DexView
import io.github.libchecker.kapk.declaredMethods
import io.github.libchecker.kapk.tryOpen
import java.util.concurrent.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class AndroidStatisticEvidenceRepositoryTest {

  @Test
  fun `resolves literal manifest Boolean values`() {
    assertEquals(true, resolveManifestBooleanValue(true) { null })
    assertEquals(true, resolveManifestBooleanValue("true") { null })
    assertEquals(false, resolveManifestBooleanValue("false") { null })
    assertEquals(true, resolveManifestBooleanValue("1") { null })
    assertEquals(false, resolveManifestBooleanValue("0") { null })
  }

  @Test
  fun `resolves referenced manifest Boolean resources`() {
    assertEquals(
      true,
      resolveManifestBooleanValue(0x7f050001) { resourceId ->
        resourceId == 0x7f050001
      }
    )
  }

  @Test
  fun `does not infer missing or invalid manifest values`() {
    assertNull(resolveManifestBooleanValue(null) { false })
    assertNull(resolveManifestBooleanValue("enabled") { false })
  }

  private val owner = "Lfixture/Together;"
  private val name = StatisticStringPattern(StatisticStringOperator.EQUAL, owner)
  private val stringQuery = StatisticDexClassQuery(name, stringConstants = listOf("marker"))
  private val methodQuery = StatisticDexClassQuery(name, methodReferences = listOf(call(listOf("I"))))
  private fun call(parameters: List<String>?) = StatisticDexMethodReference("Lfixture/Api;", "call", parameters)

  private suspend fun DexView.match(
    vararg groups: List<StatisticDexClassQuery>,
    check: () -> Unit = {},
    incomplete: () -> Unit = { error("Unexpected partial result") }
  ): List<Int> = matchGroups(groups.map { group -> group.map { it.toFilter() } }, check, incomplete) { _, _ -> }

  private suspend fun damage(delta: Int): ByteArray {
    val bytes = callsDex()
    val start = Dex.tryOpen(bytes).getOrThrow().use { dex ->
      dex.declaredMethods(setOf(owner)).getOrThrow().single { it.method.name == "use" }.code!!.offset.toInt() + 16
    }
    // The fixture starts with const-string and calls Api.call(I) at code unit 6.
    check(bytes[start].toInt() == 0x1a && bytes[start + 12].toInt() == 0x71)
    bytes.littleEndian().putShort(start + delta, -1)
    return bytes
  }

  @Test
  fun methodTableOnlyFiltersCandidatesAndDoesNotEstablishAnInvocation() = runBlocking {
    Dex.tryOpen(callsDex()).getOrThrow().use { dex ->
      fun group(vararg params: String) = listOf(methodQuery.copy(methodReferences = listOf(call(params.toList()))))
      val exact = methodQuery.copy(stringConstants = listOf("marker"))
      val wildcard = methodQuery.copy(methodReferences = listOf(call(null)))
      val other = call(null).copy(definingClass = "Lother;")
      val hits = dex.match(
        listOf(exact),
        listOf(wildcard),
        group("J"),
        group(),
        listOf(methodQuery.copy(methodReferences = listOf(other)))
      )
      assertEquals(listOf(0, 1), hits)
    }
  }

  @Test
  fun stringOnlyScanReadsBothEncodingsAndRequiresAnActualOperand() = runBlocking {
    for (jumbo in listOf(false, true)) {
      val bytes = callsDex()
      if (jumbo) {
        val at = Dex.tryOpen(bytes).getOrThrow().use {
          it.declaredMethods(setOf(owner)).getOrThrow().single { m -> m.method.name == "use" }.code!!.offset.toInt() + 16
        }
        check(bytes[at].toInt() == 0x1a && bytes[at + 4].toInt() == 0x71)
        // Extend the index to 32 bits and replace the remaining two invoke units with nops.
        bytes[at] = 0x1b
        bytes.fill(0, at + 4, at + 10)
      }
      Dex.tryOpen(bytes).getOrThrow().use {
        val unused = stringQuery.copy(stringConstants = listOf("call"))
        assertEquals(listOf(1), it.match(listOf(unused), listOf(stringQuery)))
      }
    }
  }

  @Test
  fun invalidStringOperandOnlyAffectsQueriesThatReadItsValue() = runBlocking {
    Dex.tryOpen(damage(2)).getOrThrow().use { dex ->
      assertEquals(listOf(0), dex.match(listOf(methodQuery)))
      var incomplete = false
      assertTrue(dex.match(listOf(stringQuery), incomplete = { incomplete = true }).isEmpty())
      assertTrue(incomplete)
    }
  }

  @Test
  fun malformedUnusedOverloadFallsBackWithoutDiscardingTheRealCall() = runBlocking {
    val bytes = callsDex()
    val unused = Dex.tryOpen(bytes).getOrThrow().use { dex ->
      dex.declaredMethods().getOrThrow().single { it.method.name == "call" && it.method.parameters == listOf("J") }.index
    }
    bytes.littleEndian().run { putShort(getInt(92) + 8 * unused, -1) }
    Dex.tryOpen(bytes).getOrThrow().use { assertEquals(listOf(0), it.match(listOf(methodQuery))) }
  }

  @Test
  fun negativeTableStillChecksCorruptOperandsAndCancellation() = runBlocking {
    val missing = methodQuery.copy(methodReferences = listOf(call(null).copy(definingClass = "Lmissing;")))
    Dex.tryOpen(damage(14)).getOrThrow().use { dex ->
      var incomplete = false
      assertTrue(dex.match(listOf(missing), incomplete = { incomplete = true }).isEmpty())
      assertTrue(incomplete)
      assertFailsWith<CancellationException> {
        dex.match(listOf(missing), check = { throw CancellationException() })
      }
      Unit
    }
  }

  @Test
  fun jointScanSharesInstructionsButNeverCombinesEvidenceAcrossClasses() = runBlocking {
    val first = StatisticStringPattern(StatisticStringOperator.EQUAL, "Lfixture/First;")
    val second = StatisticStringPattern(StatisticStringOperator.EQUAL, "Lfixture/Second;")
    val both = stringQuery.copy(methodReferences = methodQuery.methodReferences)
    val prefix = StatisticStringPattern(StatisticStringOperator.STARTS_WITH, "Lfixture/Tog")
    Dex.tryOpen(callsDex()).getOrThrow().use {
      val hits = it.match(
        listOf(both.copy(name = first), both.copy(name = second)),
        listOf(both.copy(name = prefix)),
        listOf(stringQuery.copy(name = first)),
        listOf(methodQuery.copy(name = second)),
        listOf(methodQuery.copy(name = first), stringQuery.copy(name = second))
      )
      assertEquals(setOf(1, 2, 3), hits.toSet())
    }
  }

  @Test
  fun earlierAlternativeStillReportsDamageBeforeLaterHit() = runBlocking {
    Dex.tryOpen(damage(14)).getOrThrow().use { dex ->
      var incomplete = false
      assertEquals(listOf(0), dex.match(listOf(methodQuery, stringQuery), incomplete = { incomplete = true }))
      assertTrue(incomplete)
      assertEquals(listOf(0), dex.match(listOf(stringQuery, methodQuery)))
    }
  }

  @Test
  fun damagedInstructionRetainsEarlyHitsAndCancellationDoesNotReplay() = runBlocking {
    Dex.tryOpen(damage(14)).getOrThrow().use { dex ->
      var incomplete = false
      assertEquals(listOf(1), dex.match(listOf(methodQuery), listOf(stringQuery), incomplete = { incomplete = true }))
      assertTrue(incomplete)
      var calls = 0
      assertFailsWith<CancellationException> {
        dex.match(listOf(stringQuery), check = { if (++calls == 2) throw CancellationException() })
      }
      assertEquals(2, calls)
    }
  }
}
