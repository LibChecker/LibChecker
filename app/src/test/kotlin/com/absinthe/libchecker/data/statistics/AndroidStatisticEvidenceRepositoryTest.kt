package com.absinthe.libchecker.data.statistics

import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDexClassQuery
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticDexMethodReference
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticStringOperator
import com.absinthe.libchecker.domain.statistics.chart.model.StatisticStringPattern
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticArtifactQuery.DexClasses
import com.absinthe.libchecker.utils.dex.BoundedDexFile
import com.absinthe.libchecker.utils.dex.IndexedMethodCode
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.dexbacked.instruction.DexBackedInstruction
import com.android.tools.smali.dexlib2.iface.ClassDef
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.MethodImplementation
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.Reference
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableArrayPayload
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction21c
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction31c
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction35c
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableStringReference
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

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

  @Test
  fun `matches method parameter types without allocating intermediate lists`() {
    val actual: List<CharSequence> = listOf(StringBuilder("Landroid/content/Context;"), "I")
    assertTrue(matchesParameterTypes(actual, null))
    assertTrue(matchesParameterTypes(actual, listOf("Landroid/content/Context;", "I")))
    assertFalse(matchesParameterTypes(actual, listOf("Landroid/content/Context;")))
    assertFalse(matchesParameterTypes(actual, listOf("Landroid/content/Context;", "J")))
  }

  private val marker = ImmutableInstruction21c(Opcode.CONST_STRING, 0, ImmutableStringReference("marker"))
  private val invoke = ImmutableInstruction35c(
    Opcode.INVOKE_STATIC,
    1,
    0,
    0,
    0,
    0,
    0,
    ImmutableMethodReference("Lapi;", "call", listOf("I"), "V")
  )
  private val stringQuery = StatisticDexClassQuery(stringConstants = listOf("marker"))
  private val methodQuery = StatisticDexClassQuery(methodReferences = listOf(StatisticDexMethodReference("Lapi;", "call", listOf("I"))))
  private var visits = 0

  private fun definition(type: String, vararg instructions: Instruction): ClassDef {
    val implementation = object : MethodImplementation by ImmutableMethodImplementation(1, emptyList<Instruction>(), null, null) {
      override fun getInstructions(): Iterable<Instruction> {
        visits++
        return instructions.asList()
      }
    }
    val method = object : Method by ImmutableMethod(type, "test", null, "V", 1, null, null, null) {
      override fun getImplementation() = implementation
    }
    return ImmutableClassDef(type, 1, "Ljava/lang/Object;", null, null, null, null, null).let { base ->
      object : ClassDef by base {
        override fun getMethods(): Iterable<Method> = listOf(method)
      }
    }
  }

  private fun callGroup(owner: String, parameters: List<String>? = null): DexClasses {
    val reference = StatisticDexMethodReference(owner, "call", parameters)
    return DexClasses(listOf(StatisticDexClassQuery(methodReferences = listOf(reference))))
  }

  private fun dexWithCall(constant: Instruction = marker): BoundedDexFile {
    val pool = DexPool(Opcodes.getDefault())
    val unused = ImmutableMethodReference("Lapi;", "call", listOf("J"), "V")
    pool.methodSection.intern(unused)
    val instructions = listOf<Instruction>(constant, ImmutableArrayPayload(2, listOf(0x71, 0)), invoke)
    val code = ImmutableMethodImplementation(1, instructions, null, null)
    val method = ImmutableMethod("Lsample;", "test", null, "V", 9, null, null, code)
    pool.internClass(ImmutableClassDef("Lsample;", 1, "Ljava/lang/Object;", null, null, null, null, listOf(method)))
    val store = MemoryDataStore()
    pool.writeTo(store)
    return BoundedDexFile(DexBackedDexFile(null, store.data))
  }

  @Test
  fun methodTableOnlyFiltersCandidatesAndDoesNotEstablishAnInvocation() {
    val dex = dexWithCall()
    val definition = dex.classes.single()
    val exact = DexClasses(listOf(methodQuery.copy(stringConstants = listOf("marker"))))
    val wildcard = callGroup("Lapi;")
    val unused = callGroup("Lapi;", listOf("J"))
    val wrongOwner = callGroup("Lother;")
    val groups = listOf(exact, wildcard, unused, wrongOwner)
    val hits = mutableListOf<DexClasses>()
    val matcher = DexClassMatcher(groups.associateWith { it.queries }, {}, { error("Unexpected incomplete read") }, hits::add)
    val candidates = checkNotNull(matcher.methodCandidates(dex))
    assertEquals(2, candidates.count { it })
    matcher.scan(definition, candidates)
    assertEquals(listOf(exact, wildcard), hits)
    val strict = DexClassMatcher(mapOf(exact to exact.queries), {}, {}, {})
    val ids = checkNotNull(strict.methodCandidates(dex))
    assertEquals(listOf("I"), dex.methodSection[ids.indices.single { ids[it] }].parameterTypes)
  }

  @Test
  fun stringOnlyScanReadsBothEncodingsAndRequiresAnActualOperand() {
    val jumbo = ImmutableInstruction31c(Opcode.CONST_STRING_JUMBO, 0, ImmutableStringReference("marker"))
    val strings = DexClasses(listOf(stringQuery))
    val unused = DexClasses(listOf(stringQuery.copy(stringConstants = listOf("call"))))
    val queries = listOf(unused, strings).associateWith { it.queries }
    for (constant in listOf(marker, jumbo)) {
      val dex = dexWithCall(constant)
      val hits = mutableListOf<DexClasses>()
      val matcher = DexClassMatcher(queries, {}, { error("Unexpected incomplete read") }, hits::add)
      matcher.scan(dex.classes.single(), matcher.methodCandidates(dex))
      assertEquals(listOf(strings), hits)
    }
  }

  @Test
  fun invalidStringOperandOnlyAffectsQueriesThatReadItsValue() {
    val dex = dexWithCall()
    val definition = dex.classes.single()
    val instruction = definition.methods.single().implementation!!.instructions.first() as DexBackedInstruction
    dex.dataBuffer.buf[instruction.instructionStart + 2] = 127
    val method = DexClasses(listOf(methodQuery))
    val hits = mutableListOf<DexClasses>()
    val methods = DexClassMatcher(mapOf(method to method.queries), {}, { error("Unused string") }, hits::add)
    methods.scan(definition, methods.methodCandidates(dex))
    assertEquals(listOf(method), hits)
    val group = DexClasses(listOf(stringQuery))
    val strings = DexClassMatcher(mapOf(group to group.queries), {}, {}, hits::add)
    assertThrows(IndexOutOfBoundsException::class.java) { strings.scan(definition, strings.methodCandidates(dex)) }
    assertEquals(listOf(method), hits)
  }

  @Test
  fun malformedUnusedOverloadFallsBackWithoutDiscardingTheRealCall() {
    val dex = dexWithCall()
    val unused = dex.methodSection.indexOfFirst { it.parameterTypes == listOf("J") }
    val offset = dex.methodSection.getOffset(unused)
    dex.buffer.buf[offset] = 127 // Unreadable owner for an ID not referenced by the code.
    val group = DexClasses(listOf(methodQuery))
    val hits = mutableListOf<DexClasses>()
    val matcher = DexClassMatcher(mapOf(group to group.queries), {}, { error("Unexpected incomplete read") }, hits::add)
    assertNull(matcher.methodCandidates(dex))
    matcher.scan(dex.classes.single())
    assertEquals(listOf(group), hits)
  }

  @Test
  fun negativeTableStillChecksCorruptOperandsAndCancellation() {
    val dex = dexWithCall()
    val definition = dex.classes.single()
    val group = callGroup("Lmissing;")
    val matcher = DexClassMatcher(mapOf(group to group.queries), {}, {}, { error("Unexpected hit") })
    val ids = checkNotNull(matcher.methodCandidates(dex))
    assertFalse(ids.any { it })
    val code = definition.methods.single().implementation as IndexedMethodCode
    assertThrows(CancellationException::class.java) {
      dex.methodCandidates(setOf("Lapi;"), { throw CancellationException() }) { _, _ -> true }
    }
    assertThrows(CancellationException::class.java) { code.visitReferences(ids, { throw CancellationException() }, { _, _ -> false }) { false } }
    val position = (code.instructions.last() as DexBackedInstruction).instructionStart
    dex.dataBuffer.buf[position + 2] = 127
    // The repository catches this read failure per entry, omits negatives and retries next time.
    assertThrows(IndexOutOfBoundsException::class.java) { matcher.scan(definition, ids) }
  }

  @Test
  fun jointScanSharesInstructionsButNeverCombinesEvidenceAcrossClasses() {
    val strings = DexClasses(listOf(stringQuery))
    val both = DexClasses(listOf(stringQuery.copy(methodReferences = methodQuery.methodReferences)))
    val methods = DexClasses(listOf(methodQuery))
    val other = StatisticDexClassQuery(StatisticStringPattern(StatisticStringOperator.EQUAL, "Lother;"))
    val alternatives = DexClasses(listOf(other, methodQuery, stringQuery))
    val groups = listOf(both, methods, strings, alternatives, DexClasses(listOf(other)))
    val hits = mutableListOf<DexClasses>()
    val matcher = DexClassMatcher(groups.associateWith { it.queries }, {}, { error("Unexpected incomplete read") }, hits::add)
    matcher.scan(definition("Lfirst;", marker))
    matcher.scan(definition("Lsecond;", invoke))
    assertEquals(listOf(strings, alternatives, methods), hits)
    assertEquals(2, visits)
    matcher.scan(definition("Lthird;", invoke, marker))
    assertEquals(listOf(strings, alternatives, methods, both), hits)
    assertEquals(3, visits)
    assertFalse(matcher.complete)
    matcher.scan(definition("Lother;"))
    assertTrue(matcher.complete)
    assertEquals(3, visits)
  }

  @Test
  fun earlierAlternativeStillReportsDamageBeforeLaterHit() {
    val broken = object : ReferenceInstruction by marker {
      override fun getReference(): Reference = error("Damaged reference")
    }
    val group = DexClasses(listOf(methodQuery, stringQuery))
    val hits = mutableListOf<DexClasses>()
    var incomplete = false
    val matcher = DexClassMatcher(mapOf(group to group.queries), {}, { incomplete = true }, hits::add)
    matcher.scan(definition("Lsample;", marker, broken))
    assertTrue(incomplete)
    assertEquals(listOf(group), hits)

    val reversed = DexClasses(group.queries.reversed())
    val early = DexClassMatcher(mapOf(reversed to reversed.queries), {}, { error("Read past the first hit") }, hits::add)
    early.scan(definition("Lsample;", marker, broken))
    assertEquals(listOf(group, reversed), hits)
  }

  @Test
  fun damagedInstructionRetainsEarlyHitsAndCancellationDoesNotReplay() {
    val broken = object : ReferenceInstruction by marker {
      override fun getReference(): Reference = error("Damaged reference")
    }
    val groups = listOf(DexClasses(listOf(methodQuery)), DexClasses(listOf(stringQuery)))
    val hits = mutableListOf<DexClasses>()
    var incomplete = false
    val queries = groups.associateWith { it.queries }
    val matcher = DexClassMatcher(queries, {}, { incomplete = true }, hits::add)
    matcher.scan(definition("Lsample;", marker, broken))
    assertTrue(incomplete)
    assertEquals(listOf(groups.last()), hits)
    val beforeCancel = visits
    val cancelled = DexClassMatcher(queries, { throw CancellationException() }, { error("Cancellation swallowed") }, hits::add)
    assertThrows(CancellationException::class.java) { cancelled.scan(definition("Lsample;", marker, invoke)) }
    assertEquals(beforeCancel, visits)
  }
}
