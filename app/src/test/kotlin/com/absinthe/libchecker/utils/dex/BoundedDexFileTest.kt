package com.absinthe.libchecker.utils.dex

import com.absinthe.libchecker.fixtures.callsDex
import com.absinthe.libchecker.fixtures.stringOffset
import com.absinthe.libchecker.fixtures.uleb
import io.github.libchecker.kapk.Dex
import io.github.libchecker.kapk.DexMethodPattern
import io.github.libchecker.kapk.IssueKind
import io.github.libchecker.kapk.findMethods
import io.github.libchecker.kapk.tryOpen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import okio.Buffer

class BoundedDexFileTest {
  private val name = "example"
  private val descriptor = "Lfixture/参数;"
  private val text = "界\u0000🌐"

  @Test
  fun boundedReadsUseUtf16LengthsAndKeepTheTerminatorOutsideTheValue() = runBlocking {
    Dex.tryOpen(callsDex()).getOrThrow().use { dex ->
      val index = dex.findString(text).getOrThrow()!!
      val method = dex.findMethods(DexMethodPattern("Lfixture/Api;", name)).getOrThrow().single()
      assertEquals(descriptor, dex.methodAt(method).getOrThrow().parameters.single())
      assertEquals(text, dex.stringAt(index, text.length).getOrThrow())
      assertNull(dex.stringAt(index, text.length - 1).getOrThrow())
      assertEquals(listOf(text), dex.stringsWithPrefix("界").getOrThrow())
    }
  }

  @Test
  fun impossibleLengthsAreRejectedEvenWhenOnlyAReadablePrefixIsRequested() = runBlocking {
    val data = callsDex()
    val index = Dex.tryOpen(data).getOrThrow().use { it.findString(name).getOrThrow()!! }
    Buffer().apply { uleb(data.size) }.readByteArray().copyInto(data, data.stringOffset(index))
    Dex.tryOpen(data).getOrThrow().use { dex ->
      assertEquals(IssueKind.MALFORMED, dex.stringAt(index, 1).issues.single().kind)
    }
  }

  @Test
  fun indirectReferencesAndBinarySearchRejectUnterminatedNamesOnlyWhenVisited() = runBlocking {
    val bytes = callsDex()
    val (index, method) = Dex.tryOpen(bytes).getOrThrow().use {
      it.findString(name).getOrThrow()!! to it.findMethods(DexMethodPattern("Lfixture/Api;", name)).getOrThrow().single()
    }
    bytes[bytes.stringOffset(index)] = (name.length - 1).toByte()
    Dex.tryOpen(bytes).getOrThrow().use { dex ->
      assertEquals(IssueKind.MALFORMED, dex.methodAt(method).issues.single().kind)
      assertEquals(IssueKind.MALFORMED, dex.stringAt(index).issues.single().kind)
      assertEquals(IssueKind.MALFORMED, dex.findString(name).issues.single().kind)
    }
  }
}
