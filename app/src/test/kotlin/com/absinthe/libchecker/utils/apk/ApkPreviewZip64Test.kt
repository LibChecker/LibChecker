package com.absinthe.libchecker.utils.apk

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ApkPreviewZip64Test {

  @Test
  fun `parses ZIP64 central directory metadata`() {
    val bytes = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN).apply {
      putInt(0x06064b50)
      putLong(44)
      putShort(45)
      putShort(45)
      putInt(0)
      putInt(0)
      putLong(70_000)
      putLong(70_000)
      putLong(9_876_543_210L)
      putLong(1_234_567_890L)
    }.array()
    val result = bytes.zip64Directory(preview = true)

    assertEquals(70_000, result.totalEntries)
    assertEquals(9_876_543_210L, result.size)
    assertEquals(1_234_567_890L, result.offset)
  }

  @Test
  fun `finds the terminal EOCD instead of a signature inside the comment`() {
    val comment = byteArrayOf(0x50, 0x4B, 0x05, 0x06, 1, 2, 3)
    val bytes = ByteBuffer.allocate(22 + comment.size).order(ByteOrder.LITTLE_ENDIAN).apply {
      putInt(0x06054b50)
      repeat(4) { putShort(0) }
      putInt(0)
      putInt(0)
      putShort(comment.size.toShort())
      put(comment)
    }.array()
    assertEquals(0, bytes.endRecord())
  }

  @Test
  fun `preview skips unrelated records and decodes only direct ABI libraries`() {
    for (charset in listOf(Charsets.UTF_8, Charset.forName("Cp437"))) {
      val output = ByteArrayOutputStream()
      ZipOutputStream(output, charset).use { zip ->
        for (name in listOf("ignore", "lib/x86/dir/nested.so", "lib/x86/libcafé.so", "lib/unknown/lib.so", "AndroidManifest.xml")) {
          zip.putNextEntry(ZipEntry(name))
          zip.write(name.toByteArray())
          zip.closeEntry()
        }
      }
      val bytes = output.toByteArray()
      // A broken first record must not hide a later valid manifest in best-effort preview.
      val directory = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(bytes.size - 22 + 16)
      bytes[directory] = 0
      val result = PreviewZipReader {}.read(bytes.size.toLong(), bytes) { start, length ->
        bytes.copyOfRange(start.toInt(), (start + length).toInt())
      }
      assertArrayEquals("AndroidManifest.xml".toByteArray(), result.manifest)
      assertEquals(listOf("libcafé.so" to "lib/x86/libcafé.so".toByteArray().size), result.nativeLibs.values.single())
    }
  }

  @Test
  fun `ZIP64 offset never consumes a neighboring extra field`() {
    val bytes = ByteBuffer.allocate(46 + 4 + 8).order(ByteOrder.LITTLE_ENDIAN).apply {
      putInt(42, -1)
      putShort(46, 1)
      putShort(48, 0)
      putShort(50, 2)
      putShort(52, 4)
    }.array()
    val location = ZipLocation(bytes, 0, 46, bytes.size)
    assertFalse(location.hasOffset)
  }
}
