package com.absinthe.libchecker.utils.apk

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class ZipDataOffsetReaderTest {

  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun `named lookup includes compressed entries and stops checking cancellation once found`() {
    val archive = temporaryFolder.newFile("mixed.zip")
    ZipOutputStream(archive.outputStream()).use { zip ->
      for (name in listOf("assets/first", "lib/x86/compressed.so")) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(1)
      }
    }
    var checks = 0
    val first = ZipDataOffsetReader.readFromCentralDirectory(archive, setOf("assets/first")) {
      if (++checks > 1) throw CancellationException()
    }
    assertEquals(setOf("assets/first"), first.keys)
    assertEquals(emptyMap<LongRange, String>(), ZipDataOffsetReader.storedLibraries(archive))
    assertFailsWith<CancellationException> {
      ZipDataOffsetReader.readFromCentralDirectory(archive, setOf("missing")) { throw CancellationException() }
    }
  }

  @Test
  fun `reads a standard ZIP entry offset and ignores EOCD signatures in comments`() {
    val entryName = "lib/arm64-v8a/libsample.so"
    val content = "standard-entry".toByteArray()
    val archive = temporaryFolder.newFile("standard.zip")
    ZipOutputStream(archive.outputStream()).use { zip ->
      zip.setComment("noise-PK\u0005\u0006-noise")
      zip.putNextEntry(
        ZipEntry(entryName).apply {
          method = ZipEntry.STORED
          size = content.size.toLong()
          compressedSize = content.size.toLong()
          crc = CRC32().apply { update(content) }.value
        }
      )
      zip.write(content)
      zip.closeEntry()
    }

    val offset = checkNotNull(ZipDataOffsetReader.readFromCentralDirectory(archive, setOf(entryName))[entryName])

    assertEntryContent(archive, offset, content)
  }

  @Test
  fun `reads a ZIP64 local header offset from the central directory extra field`() {
    val entryName = "lib/arm64-v8a/libsample.so"
    val content = "zip64-entry".toByteArray()
    val archiveBytes = createZip64Archive(entryName, content)
    val archive = temporaryFolder.newFile("zip64.zip").apply { writeBytes(archiveBytes) }

    val offset = checkNotNull(ZipDataOffsetReader.readFromCentralDirectory(archive, setOf(entryName))[entryName])

    assertEquals((LOCAL_FILE_HEADER_SIZE + entryName.toByteArray().size).toLong(), offset)
    assertEquals(mapOf((offset until offset + content.size) to "libsample.so"), ZipDataOffsetReader.storedLibraries(archive))
    assertEntryContent(archive, offset, content)
  }

  @Test
  fun `signature scan resolves ZIP64 directory size even when its offset fits in ZIP32`() {
    val apk = temporaryFolder.newFile("signature.apk")
    for (classicOffset in listOf(true, false)) {
      apk.writeBytes(createZip64Archive("META-INF/CERT.RSA", byteArrayOf(), classicOffset))
      assertEquals(listOf("V1"), ApkSignatureSchemeDetector.detect(apk))
    }
  }

  @Test
  fun `a ZIP64 record cannot overlap its locator`() {
    val bytes = createZip64Archive("META-INF/CERT.RSA", byteArrayOf())
    val locator = bytes.size - ZipEntry.ENDHDR - 20
    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putLong(locator + 8, locator.toLong())
    val apk = temporaryFolder.newFile("bad-locator.apk").apply { writeBytes(bytes) }
    assertEquals(emptyList<String>(), ApkSignatureSchemeDetector.detect(apk))
    assertEquals(emptyMap<String, Long>(), ZipDataOffsetReader.readFromCentralDirectory(apk, setOf("META-INF/CERT.RSA")))
  }

  @Test
  fun `preview fetches the ZIP64 record only when outside the supplied tail`() {
    val content = "manifest".toByteArray()
    val bytes = createZip64Archive("AndroidManifest.xml", content)
    for (tailSize in listOf(bytes.size, 42)) {
      val lengths = mutableListOf<Long>()
      val result = PreviewZipReader {}.read(bytes.size.toLong(), bytes.copyOfRange(bytes.size - tailSize, bytes.size)) { start, length ->
        lengths.add(length)
        bytes.copyOfRange(start.toInt(), (start + length).toInt())
      }
      assertContentEquals(content, result.manifest)
      val directory = 46L + "AndroidManifest.xml".length + 12
      val expected = listOf(directory, 30L, content.size.toLong())
      assertEquals(if (tailSize == bytes.size) expected else listOf(56L) + expected, lengths)
    }
  }

  @Test
  fun `local seeks do not disturb a record spanning a directory window`() {
    val apk = temporaryFolder.newFile("windows.apk")
    val names = listOf("lib/x86/first.so", "unused", "unused2", "lib/x86/last.so", "META-INF/key.rSa")
    ZipOutputStream(apk.outputStream()).use { zip ->
      names.forEachIndexed { index, name ->
        zip.putNextEntry(
          ZipEntry(name).apply {
            comment = "x".repeat(60_000)
            method = ZipEntry.STORED
            size = 1
            crc = CRC32().apply { update(index) }.value
          }
        )
        zip.write(index)
        zip.closeEntry()
      }
    }
    val offsets = ZipDataOffsetReader.readFromCentralDirectory(apk, setOf(names[0], names[3]))
    assertEntryContent(apk, offsets.getValue(names[0]), byteArrayOf(0))
    assertEntryContent(apk, offsets.getValue(names[3]), byteArrayOf(3))
    assertEquals(listOf("first.so", "last.so"), ZipDataOffsetReader.storedLibraries(apk).values.toList())
    assertEquals(listOf("V1"), ApkSignatureSchemeDetector.detect(apk))
  }

  @Test
  fun `an overstated directory length does not discard a complete requested entry`() {
    val archive = temporaryFolder.newFile("short.zip")
    val name = "lib/x86/lib库.so"
    ZipOutputStream(archive.outputStream()).use { zip ->
      zip.putNextEntry(ZipEntry(name))
      zip.write(1)
      zip.closeEntry()
    }
    val bytes = archive.readBytes()
    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(bytes.size - ZipEntry.ENDHDR + ZipEntry.ENDSIZ, 8192)
    archive.writeBytes(bytes)
    val offset = ZipDataOffsetReader.readFromCentralDirectory(archive, setOf(name)).getValue(name)
    assertEquals(ZipEntry.LOCHDR.toLong() + name.toByteArray().size, offset)
  }

  @Test
  fun `falls back to kapk for Unicode extra field names`() {
    val entryName = "lib/arm64-v8a/lib库.so"
    val content = "unicode-entry".toByteArray()
    val archive = temporaryFolder.newFile("unicode.zip")
    val alias = "lib/arm64-v8a/alias.so"
    val name = entryName.toByteArray()
    // Info-ZIP Unicode Path extra field, bound to the ASCII name by its CRC.
    val unicode = ByteBuffer.allocate(9 + name.size).order(ByteOrder.LITTLE_ENDIAN)
      .putShort(0x7075).putShort((name.size + 5).toShort()).put(1)
      .putInt(CRC32().apply { update(alias.toByteArray()) }.value.toInt()).put(name).array()
    ZipOutputStream(archive.outputStream(), Charsets.US_ASCII).use { zip ->
      zip.putNextEntry(
        ZipEntry(alias).apply {
          method = ZipEntry.STORED
          size = content.size.toLong()
          crc = CRC32().apply { update(content) }.value
          extra = unicode
        }
      )
      zip.write(content)
      zip.closeEntry()
    }

    assertEquals(emptyMap<String, Long>(), ZipDataOffsetReader.readFromCentralDirectory(archive, setOf(entryName)))
    val offset = checkNotNull(ZipDataOffsetReader.read(archive, setOf(entryName))[entryName])

    assertEntryContent(archive, offset, content)
    assertEquals(emptyMap<String, Long>(), ZipDataOffsetReader.read(archive, setOf(entryName, "missing")))
  }

  private fun assertEntryContent(file: File, offset: Long, expected: ByteArray) {
    val actual = ByteArray(expected.size)
    RandomAccessFile(file, "r").use { input ->
      input.seek(offset)
      input.readFully(actual)
    }
    assertContentEquals(expected, actual)
  }

  private fun createZip64Archive(entryName: String, content: ByteArray, classicOffset: Boolean = false): ByteArray {
    val name = entryName.toByteArray()
    val output = ByteArrayOutputStream()

    output.writeUInt32(LOCAL_FILE_HEADER_SIGNATURE)
    output.writeUInt16(ZIP64_VERSION)
    output.writeUInt16(0)
    output.writeUInt16(STORED_METHOD)
    output.writeUInt16(0)
    output.writeUInt16(0)
    output.writeUInt32(0)
    output.writeUInt32(content.size.toLong())
    output.writeUInt32(content.size.toLong())
    output.writeUInt16(name.size)
    output.writeUInt16(0)
    output.write(name)
    output.write(content)

    val centralDirectoryOffset = output.size().toLong()
    val zip64ExtraSize = Short.SIZE_BYTES * 2 + Long.SIZE_BYTES
    output.writeUInt32(CENTRAL_DIRECTORY_SIGNATURE)
    output.writeUInt16(ZIP64_VERSION)
    output.writeUInt16(ZIP64_VERSION)
    output.writeUInt16(0)
    output.writeUInt16(STORED_METHOD)
    output.writeUInt16(0)
    output.writeUInt16(0)
    output.writeUInt32(0)
    output.writeUInt32(content.size.toLong())
    output.writeUInt32(content.size.toLong())
    output.writeUInt16(name.size)
    output.writeUInt16(zip64ExtraSize)
    output.writeUInt16(0)
    output.writeUInt16(0)
    output.writeUInt16(0)
    output.writeUInt32(0)
    output.writeUInt32(UINT32_MAX)
    output.write(name)
    output.writeUInt16(ZIP64_EXTRA_FIELD_ID)
    output.writeUInt16(Long.SIZE_BYTES)
    output.writeUInt64(0)
    val centralDirectorySize = output.size() - centralDirectoryOffset

    val zip64EocdOffset = output.size().toLong()
    output.writeUInt32(ZIP64_EOCD_SIGNATURE)
    output.writeUInt64(ZIP64_EOCD_RECORD_SIZE)
    output.writeUInt16(ZIP64_VERSION)
    output.writeUInt16(ZIP64_VERSION)
    output.writeUInt32(0)
    output.writeUInt32(0)
    output.writeUInt64(1)
    output.writeUInt64(1)
    output.writeUInt64(centralDirectorySize)
    output.writeUInt64(centralDirectoryOffset)

    output.writeUInt32(ZIP64_EOCD_LOCATOR_SIGNATURE)
    output.writeUInt32(0)
    output.writeUInt64(zip64EocdOffset)
    output.writeUInt32(1)

    output.writeUInt32(EOCD_SIGNATURE)
    output.writeUInt16(0)
    output.writeUInt16(0)
    output.writeUInt16(UINT16_MAX)
    output.writeUInt16(UINT16_MAX)
    output.writeUInt32(UINT32_MAX)
    output.writeUInt32(if (classicOffset) centralDirectoryOffset else UINT32_MAX)
    output.writeUInt16(0)
    return output.toByteArray()
  }

  private fun ByteArrayOutputStream.writeUInt16(value: Int) {
    repeat(Short.SIZE_BYTES) { index -> write(value ushr (index * 8) and 0xff) }
  }

  private fun ByteArrayOutputStream.writeUInt32(value: Long) {
    repeat(Int.SIZE_BYTES) { index -> write((value ushr (index * 8) and 0xff).toInt()) }
  }

  private fun ByteArrayOutputStream.writeUInt64(value: Long) {
    repeat(Long.SIZE_BYTES) { index -> write((value ushr (index * 8) and 0xff).toInt()) }
  }

  private companion object {
    private const val LOCAL_FILE_HEADER_SIGNATURE = 0x04034b50L
    private const val CENTRAL_DIRECTORY_SIGNATURE = 0x02014b50L
    private const val ZIP64_EOCD_SIGNATURE = 0x06064b50L
    private const val ZIP64_EOCD_LOCATOR_SIGNATURE = 0x07064b50L
    private const val EOCD_SIGNATURE = 0x06054b50L
    private const val ZIP64_EOCD_RECORD_SIZE = 44L
    private const val UINT32_MAX = 0xffffffffL
    private const val UINT16_MAX = 0xffff
    private const val ZIP64_EXTRA_FIELD_ID = 0x0001
    private const val ZIP64_VERSION = 45
    private const val STORED_METHOD = 0
    private const val LOCAL_FILE_HEADER_SIZE = 30
  }
}
