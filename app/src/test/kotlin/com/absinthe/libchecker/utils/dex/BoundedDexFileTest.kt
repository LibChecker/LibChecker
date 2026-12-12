package com.absinthe.libchecker.utils.dex

import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import com.android.tools.smali.dexlib2.writer.DexDataWriter
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class BoundedDexFileTest {
  private val name = "example"
  private val descriptor = "Lsample/参数;"
  private val text = "界\u0000🌐"

  private fun fixture(): DexBackedDexFile {
    val pool = DexPool(Opcodes.getDefault())
    pool.methodSection.intern(ImmutableMethodReference("Lsample/Owner;", name, listOf(descriptor), "V"))
    pool.stringSection.intern(text)
    val store = MemoryDataStore()
    pool.writeTo(store)
    return DexBackedDexFile(null, store.data)
  }

  @Test
  fun boundedReadsUseUtf16LengthsAndKeepTheTerminatorOutsideTheValue() {
    val dex = BoundedDexFile(fixture())
    val index = dex.stringSection.binarySearch(text)
    assertEquals(text, dex.stringReferences[index].string)
    assertEquals(descriptor, dex.methodSection.single().parameterTypes.single())
    assertEquals(text, dex.readBoundedString(index, text.length))
    assertNull(dex.readBoundedString(index, text.length - 1))
    assertEquals("界", dex.readBoundedString(index, 1, prefixOnly = true))
  }

  @Test
  fun impossibleLengthsAreRejectedEvenWhenOnlyAReadablePrefixIsRequested() {
    val dex = fixture()
    val index = dex.stringSection.indexOf(name)
    val offset = dex.buffer.readSmallUint(dex.stringSection.getOffset(index))
    val data = dex.dataBuffer.buf
    ByteArrayOutputStream().apply { DexDataWriter.writeUleb128(this, data.size) }.toByteArray().copyInto(data, offset)
    assertThrows(IllegalArgumentException::class.java) { dex.readBoundedString(index, 1, prefixOnly = true) }
  }

  @Test
  fun indirectReferencesAndBinarySearchRejectUnterminatedNamesOnlyWhenVisited() {
    val source = fixture()
    val index = source.stringSection.indexOf(name)
    val offset = source.buffer.readSmallUint(source.stringSection.getOffset(index))
    source.dataBuffer.buf[offset] = (name.length - 1).toByte()
    val dex = BoundedDexFile(source)
    val method = dex.methodSection.single()
    assertEquals("Lsample/Owner;", method.definingClass)
    assertEquals(descriptor, method.parameterTypes.single())
    assertThrows(IllegalArgumentException::class.java) { method.name }
    assertThrows(IllegalArgumentException::class.java) { dex.stringReferences[index].string }
    assertThrows(IllegalArgumentException::class.java) { dex.stringSection.binarySearch(name) }
  }
}
