package com.absinthe.libchecker.utils.elf

import com.absinthe.libchecker.annotation.ET_NOT_ELF
import com.absinthe.libchecker.domain.app.detail.action.AppElfDetail
import io.github.libchecker.kapk.Elf
import io.github.libchecker.kapk.ParseResult
import io.github.libchecker.kapk.layoutEvidence
import io.github.libchecker.kapk.withDetails
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class ElfCompatibilityTest {
  @get:Rule
  val directory = TemporaryFolder()

  @Test
  fun sectionsAreOptionalForPageSizeAndOrderedDependencies() = runBlocking {
    for (wide in listOf(false, true)) {
      for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
        val bytes = library(wide, order)
        bothSources(bytes) { layout, detail ->
          assertEquals(3, layout.elfType)
          assertEquals(4096, layout.pageSize)
          assertEquals(listOf("libz.so", "liba.so", "libz.so"), detail.deps)
          assertTrue(detail.entryPoints.isEmpty())
          assertTrue(detail.isStripped)
        }
      }
    }
  }

  @Test
  fun extendedCountAndStringsBeyondTheMemoryLimitSupportBackwardReads() = runBlocking {
    val bytes = library(true, ByteOrder.BIG_ENDIAN, extended = true, strings = 1024 * 1024 + 8192)
    bothSources(bytes) { layout, detail ->
      assertEquals(4096, layout.pageSize)
      assertEquals(listOf("libz.so", "liba.so", "libz.so"), detail.deps)
    }
  }

  @Test
  fun onlyDefinedGlobalJniFunctionsFromFirstSymbolTableAreShown() = runBlocking {
    for (wide in listOf(false, true)) {
      val bytes = library(wide, ByteOrder.LITTLE_ENDIAN)
      val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
      val sectionSize = if (wide) 64 else 40
      val symbolSize = if (wide) 24 else 16
      if (wide) data.putLong(40, 512) else data.putInt(32, 512)
      data.putShort(if (wide) 60 else 48, 4)
      fun section(index: Int, type: Int, offset: Int) {
        val at = 512 + index * sectionSize
        data.putInt(at + 4, type)
        data.putInt(at + if (wide) 24 else 16, offset)
        data.putInt(at + if (wide) 32 else 20, if (type == 3) 512 else 6 * symbolSize)
        data.putInt(at + if (wide) 40 else 24, 1)
        data.putInt(at + if (wide) 56 else 36, symbolSize)
      }
      section(1, 3, 4090)
      section(2, 11, 1024)
      section(3, 2, 2048)
      val longName = "Java_" + "x".repeat(300)
      data.position(4091)
      data.put("JNI_OnLoad\u0000other\u0000$longName\u0000".toByteArray())
      fun symbol(index: Int, name: Int, info: Int = 0x12, defined: Boolean = true) {
        val at = 1024 + index * symbolSize
        data.putInt(at, name)
        data.put(at + if (wide) 4 else 12, info.toByte())
        data.putShort(at + if (wide) 6 else 14, if (defined) 1 else 0)
      }
      symbol(0, 1)
      symbol(1, 1, defined = false)
      symbol(2, 1, info = 0x02)
      symbol(3, 1, info = 0x11)
      symbol(4, 12)
      symbol(5, 18)
      bothSources(bytes) { layout, detail ->
        assertEquals(listOf("JNI_OnLoad", longName), detail.entryPoints)
        assertFalse(detail.isStripped)
        assertEquals(4096, layout.pageSize)
      }
      data.putShort(if (wide) 60 else 48, 3)
      bothSources(bytes) { _, detail -> assertTrue(detail.isStripped) }
    }
  }

  @Test
  fun incompleteHeaderAndTruncatedTablesDoNotExposeStaleBytes() = runBlocking {
    val bytes = library(true, ByteOrder.LITTLE_ENDIAN)
    for ((length, expected) in listOf(63 to ElfInfo(ET_NOT_ELF), 121 to ElfInfo(3, 16384), 8202 to ElfInfo(3, 4096))) {
      val truncated = bytes.copyOf(length)
      val file = directory.newFile().apply { writeBytes(truncated) }
      assertEquals(expected, file.readElfLayout({}))
      assertFailsWith<IOException> { file.readElfDetail {} }
      val result = truncated.inputStream().use { input ->
        Elf.withDetails(input, size = length.toLong()) { view ->
          val first = view.layoutEvidence()
          assertTrue(view.recoverNeeded() is ParseResult.Failure)
          assertEquals(first, view.layoutEvidence())
          first
        }
      }
      assertEquals(expected, result.toElfInfo {} ?: ElfInfo(ET_NOT_ELF))
    }
  }

  @Test
  fun cancellationWhileWalkingDynamicEntriesIsNotReportedAsAnEmptyResult() = runBlocking {
    val bytes = library(false, ByteOrder.LITTLE_ENDIAN)
    val file = directory.newFile().apply { writeBytes(bytes) }
    var checks = 0
    assertFailsWith<CancellationException> {
      Elf.withDetails(file, checkCancelled = { if (++checks == 8) throw CancellationException() }) {
        it.recoverNeeded()
      }
    }
    Unit
  }

  private suspend fun bothSources(bytes: ByteArray, verify: (ElfInfo, AppElfDetail) -> Unit) {
    val file = directory.newFile().apply { writeBytes(bytes) }
    verify(file.readElfLayout({}), file.readElfDetail {})
    val layout = bytes.inputStream().use { Elf.layoutEvidence(it, bytes.size.toLong()) }
    val detail = bytes.inputStream().use { input ->
      Elf.withDetails(input, size = bytes.size.toLong(), temporaryDirectory = directory.root) { view ->
        val first = view.readAppDetail {}
        assertEquals(first, view.readAppDetail {})
        first
      }
    }
    verify(requireNotNull(layout.toElfInfo {}), detail.requireDetail())
  }

  // Two load segments and a dynamic table. DT_STRTAB is a virtual address in the second segment.
  private fun library(wide: Boolean, order: ByteOrder, extended: Boolean = false, strings: Int = 8192): ByteArray {
    val data = ByteBuffer.allocate(strings + 32).order(order)
    val programSize = if (wide) 56 else 32
    val stride = if (wide) 16 else 8
    fun word(at: Int, value: Long) {
      if (wide) data.putLong(at, value) else data.putInt(at, value.toInt())
    }
    data.put(byteArrayOf(0x7f, 69, 76, 70))
    data.put(4, if (wide) 2 else 1)
    data.put(5, if (order == ByteOrder.BIG_ENDIAN) 2 else 1)
    data.put(6, 1)
    data.putShort(16, 3)
    data.putInt(20, 1)
    data.putShort(if (wide) 52 else 40, if (wide) 64 else 52)
    word(if (wide) 32 else 28, 64)
    if (extended) {
      word(if (wide) 40 else 32, 512)
      data.putShort(if (wide) 60 else 48, 1)
    }
    data.putShort(if (wide) 54 else 42, programSize.toShort())
    data.putShort(if (wide) 56 else 44, if (extended) -1 else 3)
    data.putShort(if (wide) 58 else 46, if (wide) 64 else 40)
    if (extended) data.putInt(512 + if (wide) 44 else 28, 3)
    val address = if (wide) 0x100000000L else 0xf0000000L
    fun segment(index: Int, type: Int, offset: Int, virtual: Long, alignment: Long) {
      val at = 64 + index * programSize
      data.putInt(at, type)
      word(at + if (wide) 8 else 4, offset.toLong())
      word(at + if (wide) 16 else 8, virtual)
      val length = when (index) {
        0 -> 512L
        1 -> 48L
        else -> 5L * stride
      }
      word(at + if (wide) 32 else 16, length)
      word(at + if (wide) 40 else 20, length)
      word(at + if (wide) 48 else 28, alignment)
    }
    segment(0, 1, 0, 0, 16384)
    segment(1, 1, strings - 16, address, 4096)
    segment(2, 2, 256, 0, 8)
    for ((index, value) in listOf(9L, 1L, 9L, address + 16).withIndex()) {
      word(256 + index * stride, if (index == 3) 5 else 1)
      word(256 + index * stride + stride / 2, value)
    }
    data.position(strings + 1)
    data.put("liba.so\u0000libz.so\u0000".toByteArray())
    return data.array()
  }
}
