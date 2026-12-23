package com.absinthe.libchecker.utils.elf

import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ElfLinkEvidenceTest {
  private fun fixture(wide: Boolean, order: ByteOrder = ByteOrder.LITTLE_ENDIAN): ByteArray {
    val data = ByteBuffer.allocate(1024).order(order)
    val sh = if (wide) 64 else 40
    val sym = if (wide) 24 else 16
    val dyn = if (wide) 16 else 8
    fun word(at: Int, value: Int) {
      if (wide) data.putLong(at, value.toLong()) else data.putInt(at, value)
    }
    data.putInt(0, if (order == ByteOrder.LITTLE_ENDIAN) 0x464c457f else 0x7f454c46)
    data.put(4, if (wide) 2 else 1)
    data.put(5, if (order == ByteOrder.LITTLE_ENDIAN) 1 else 2)
    data.putShort(16, 3)
    word(if (wide) 40 else 32, 64)
    data.putShort(if (wide) 58 else 46, sh.toShort())
    data.putShort(if (wide) 60 else 48, 4)
    fun section(index: Int, type: Int, start: Int, size: Int, stride: Int) {
      val base = 64 + sh * index
      data.putInt(base + 4, type)
      word(base + if (wide) 24 else 16, start)
      word(base + if (wide) 32 else 20, size)
      data.putInt(base + if (wide) 40 else 24, 1)
      word(base + if (wide) 56 else 36, stride)
    }
    section(1, 3, 600, 400, 0)
    section(2, 6, 320, 2 * dyn, dyn)
    section(3, 11, 368, 7 * sym, sym)
    word(320, 1)
    word(320 + dyn / 2, 1)
    data.position(601)
    data.put("libanchor.so\u0000".toByteArray())
    fun symbol(index: Int, name: String, section: Short = 4, visibility: Byte = 0) {
      val start = 368 + index * sym
      data.putInt(start, data.position() - 600)
      val info = start + if (wide) 4 else 12
      data.put(info, 0x12)
      data.put(info + 1, visibility)
      data.putShort(info + 2, section)
      data.put((name + '\u0000').toByteArray())
    }
    symbol(1, "Java_org_demo_camera_Bridge_start")
    symbol(2, "Java_org_demo_imported_Bridge_start", 0)
    symbol(3, "Java_org_demo_hidden_Bridge_start", visibility = 2)
    symbol(4, "aurora_start")
    symbol(5, "aurora_stop")
    symbol(6, "aurora_init")
    return data.array()
  }

  private fun slice(data: ByteArray) = ElfSlice(data.size.toLong()) { dst, pos -> dst.put(data, pos.toInt(), dst.remaining()) }

  @Test
  fun onlyDefinedVisibleFunctionsContributeAcrossElfClasses() {
    for (wide in listOf(true, false)) {
      val bytes = fixture(wide)
      val elf = ElfLinkEvidence(slice(bytes)) {}
      assertEquals(setOf("libanchor.so"), elf.dependencies())
      assertEquals(setOf("jni:org_demo_camera", "api:aurora"), requireNotNull(elf.symbolTable()).signatures(slice(bytes), {}, "libaurora.so"))
    }
  }

  @Test
  fun headerReadsRespectEndianClassAndSliceBounds() {
    for (wide in listOf(false, true)) {
      val bytes = fixture(wide, ByteOrder.BIG_ENDIAN)
      val elf = ElfLinkEvidence(slice(bytes)) {}
      assertEquals(setOf("libanchor.so"), elf.dependencies())
      assertEquals(setOf("jni:org_demo_camera", "api:aurora"), requireNotNull(elf.symbolTable()).signatures(slice(bytes), {}, "libaurora.so"))
      assertThrows(EOFException::class.java) { ElfLinkEvidence(slice(bytes.copyOf(if (wide) 63 else 51))) {} }
      for (field in listOf(0, 4, if (wide) 58 else 46, if (wide) 60 else 48)) {
        val broken = bytes.clone().apply { this[field] = if (field == 0) 0 else 127 }
        assertThrows(IllegalArgumentException::class.java) { ElfLinkEvidence(slice(broken)) {} }
      }
    }
  }

  @Test
  fun reusedTablesDoNotLeakSectionsAcrossLibraries() {
    val buffers = ElfLinkEvidence.Buffers()
    val data = fixture(true)
    val elf = ElfLinkEvidence(slice(data), buffers) {}
    val symbols = requireNotNull(elf.symbolTable())
    assertEquals(setOf("libanchor.so"), elf.dependencies())
    val other = fixture(false, ByteOrder.BIG_ENDIAN).apply { this[49] = 1 }
    val next = ElfLinkEvidence(slice(other), buffers) {}
    assertThrows(IllegalStateException::class.java) { next.dependencies() }
    assertNull(next.symbolTable())
    assertEquals(setOf("jni:org_demo_camera", "api:aurora"), symbols.signatures(slice(data), {}, "libaurora.so"))
  }

  @Test
  fun truncatedDynamicTableCannotSilentlyRemoveCompetingConsumers() {
    for (wide in listOf(true, false)) {
      val bytes = fixture(wide)
      val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
      val length = 64 + 2 * (if (wide) 64 else 40) + (if (wide) 32 else 20)
      data.putInt(length, if (wide) 16 else 8)
      assertThrows(IllegalStateException::class.java) { ElfLinkEvidence(slice(bytes)) {}.dependencies() }
      data.putInt(length, 0)
      assertThrows(IllegalArgumentException::class.java) { ElfLinkEvidence(slice(bytes)) {}.dependencies() }
    }
  }

  @Test
  fun nearbyReverseLookupsAndBulkReadsShareOneBoundedWindow() {
    val data = ByteArray(8192)
    "libfirst.so".toByteArray().copyInto(data, 7890)
    "libsecond.so".toByteArray().copyInto(data, 8000)
    var reads = 0
    val source = ElfSlice(data.size.toLong()) { buffer, offset ->
      reads++
      buffer.put(data, offset.toInt(), buffer.remaining())
    }
    assertEquals("libsecond.so", source.readString(8000))
    assertEquals("libfirst.so", source.readString(7890))
    val bytes = ByteArray(11)
    source.read(7890, bytes, bytes.size)
    assertEquals("libfirst.so", String(bytes))
    assertEquals(1, reads)
    assertThrows(EOFException::class.java) { source.read(8190, bytes, bytes.size) }
  }

  @Test
  fun malformedSliceCannotReadAdjacentEntryAndCancellationPropagates() {
    val bytes = fixture(false)
    var cancelled = false
    val check = { if (cancelled) throw CancellationException() }
    val elf = ElfLinkEvidence(slice(bytes), checkCancelled = check)
    val symbols = requireNotNull(elf.symbolTable())
    assertThrows(EOFException::class.java) { symbols.signatures(slice(bytes.copyOf(800)), check, "libaurora.so") }
    cancelled = true
    assertThrows(CancellationException::class.java) { elf.dependencies() }
    assertThrows(CancellationException::class.java) { symbols.signatures(slice(bytes), check, "libaurora.so") }
  }

  @Test
  fun reusedSectionMetadataReadsOnlySymbolAndStringTables() {
    val data = fixture(true)
    val table = requireNotNull(ElfLinkEvidence(slice(data)) {}.symbolTable())
    val offsets = mutableListOf<Long>()
    val next = ElfSlice(data.size.toLong()) { dst, pos ->
      offsets.add(pos)
      dst.put(data, pos.toInt(), dst.remaining())
    }
    assertEquals(setOf("jni:org_demo_camera", "api:aurora"), table.signatures(next, {}, "libaurora_backend.so"))
    assertEquals(setOf(368L, 600L), offsets.toSet())
    assertEquals(setOf("jni:org_demo_camera"), table.signatures(slice(data), {}, "libunrelated.so"))
  }

  @Test
  fun repeatedJniPackagesKeepBoundariesAndMalformedNamesDoNotHideLaterEvidence() {
    val names = listOf(
      "Java_org_demo_camera_Bridge_open",
      "Java_org_demo_camera_Adapter_close",
      "Java_org_demo_camera_more_Bridge_close",
      "Java_org_demo_filter_Bridge_open",
      "Java_org_demo_filter_Bridge_open__Lorg_demo_camera_View_2",
      "Java_org_1demo_camera_Bridge_open",
      "Java_org_demo_other_Bridge_" + "x".repeat(200),
      "Java_org_demo_after_Bridge_open"
    )
    val start = names.size * 24
    val data = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN)
    data.position(start + 1)
    names.forEachIndexed { index, name ->
      data.putInt(index * 24, data.position() - start)
      data.put(index * 24 + 4, 0x12)
      data.putShort(index * 24 + 6, 4)
      data.put(name.toByteArray()).put(0)
    }
    val symbols = SymbolTable(0, start, start.toLong(), data.position() - start, true, data.order())
    val expected = setOf("jni:org_demo_camera", "jni:org_demo_camera_more", "jni:org_demo_filter", "jni:org_demo_after")
    for (jniOnly in listOf(false, true)) {
      assertEquals(expected, symbols.signatures(slice(data.array()), {}, "libcamera.so", jniOnly))
    }
  }

  @Test
  fun jniPackagesExcludeClassMethodAndOverloadParameters() {
    assertEquals("jni:org_demo_camera", exportSignature("Java_org_demo_camera_Bridge_open__Landroid_view_Surface_2"))
    assertEquals("jni:com_example_sdk_video", exportSignature("Java_com_example_sdk_video_Native_init"))
    assertNull(exportSignature("Java_org_demo_Bridge_open__Lorg_demo_camera_View_2"))
    assertNull(exportSignature("Java_org_demo_x_Bridge_open"))
    assertNull(exportSignature("Java_org_1demo_camera_Bridge_open"))
    assertNull(exportSignature("Java__invalid"))
    assertEquals("jni:org_demo_camera", exportSignature("Java_org_demo_camera_Aurora_1Bridge_native_1open"))
    assertEquals("jni:org_demo_camera_video", exportSignature("Java_org_demo_camera_video_Bridge__1open"))
    assertEquals("jni:org_demo_camera_video", exportSignature("Java_org_demo_camera_video__00024Bridge_open___3I"))
    assertNull(exportSignature("Java_org_demo_Aurora_native_1open"))
    assertNull(exportSignature("Java_org_demo_Aurora_1Bridge_open"))
    assertNull(exportSignature("Java_org_demo_Aurora_native_00024open"))
  }

  @Test
  fun handlesNestedNamesWithoutUsingCommonJniHooksOrShortSymbols() {
    assertEquals("cpp:Aurora", exportSignature("_ZN6Aurora6Filter5startEv"))
    assertEquals("cpp:Aurora", exportSignature("_ZNK6Aurora6Filter5startEv"))
    assertNull(exportSignature("JNI_OnLoad"))
    assertNull(exportSignature("_ZN3std3fooEv"))
    assertNull(exportSignature("_ZN999999999999999999999999999x"))
    assertNull(exportSignature("Java_org_demo_1escape_Bridge_call"))
  }
}
