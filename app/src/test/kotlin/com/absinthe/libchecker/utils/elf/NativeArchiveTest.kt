package com.absinthe.libchecker.utils.elf

import com.absinthe.libchecker.annotation.ET_DYN
import com.absinthe.libchecker.annotation.ET_NOT_ELF
import com.absinthe.libchecker.compat.ZipFileCompat
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class NativeArchiveTest {
  @get:Rule
  val folder = TemporaryFolder()

  private val path = "lib/arm64-v8a/libexample.so"

  @Test
  fun storedAndCompressedLibrariesKeepOrderAlignmentAndSectionEvidence() = runBlocking {
    val bytes = library()
    val asset = "assets/nested/libexample.so"
    val apk = archive(path to bytes, "res/unused" to ByteArray(3), asset to bytes)
    NativeArchive.open(apk) {}.use { zip ->
      assertEquals(listOf(path, asset), zip.entries().map { it.name })
      assertNull(zip.detail("lib/arm64-v8a/missing.so"))
      for (name in listOf(path, asset)) {
        val detail = checkNotNull(zip.detail(name))
        assertEquals(listOf("libz.so", "liba.so", "libz.so"), detail.deps)
        assertEquals(listOf("JNI_OnLoad"), detail.entryPoints)
        assertEquals(true, detail.isStripped)
      }
    }
    NativeArchive.open(apk) {}.use { zip ->
      val entries = zip.entries()
      val stored = entries.filter { it.method == ZipEntry.STORED }
      val offset = zip.offsets(stored).getValue(path)
      RandomAccessFile(apk, "r").use {
        it.seek(offset)
        assertContentEquals(bytes, ByteArray(bytes.size).also(it::readFully))
      }
      val alignment = java.lang.Long.lowestOneBit(offset)
      assertEquals(ElfInfo(ET_DYN, 16384, alignment), zip.layout(stored.single()))
      assertEquals(ElfInfo(ET_DYN, 16384), zip.layout(entries.last()))
    }
  }

  @Test
  fun prefixSelectionKeepsNestedLibrariesAndExactDirectoryBoundaries() = runBlocking {
    val nested = "lib/arm64-v8a/sub/libnested.so"
    val asset = "assets/nested/libasset.so"
    val apk = archive(
      path to library(),
      nested to library(4096),
      "lib/arm64-v8a-extra/libother.so" to library(),
      asset to library(),
      "assets/archive.so.bak" to byteArrayOf(1)
    )
    NativeArchive.open(apk) {}.use { zip ->
      val arm = zip.entries("lib/arm64-v8a/")
      assertEquals(listOf(path, nested), arm.map { it.name })
      val offsets = zip.offsets(arm)
      assertEquals(listOf(path, nested), offsets.keys.toList())
      for (entry in arm) {
        assertEquals(NativeArchive.alignment(offsets.getValue(entry.name)), zip.layout(entry).zipAlignment)
      }
      assertEquals(listOf(asset), zip.entries("assets/").map { it.name })
      assertEquals(4, zip.entries().size)
    }
  }

  @Test
  fun incompleteDynamicTableDoesNotEraseLoadAlignmentOrSiblings() = runBlocking {
    val damaged = library()
    // The legacy dependency reader can still follow DT_STRTAB without DT_STRSZ.
    ByteBuffer.wrap(damaged).order(ByteOrder.LITTLE_ENDIAN).putLong(256 + 4 * 16, 0)
    val bad = "lib/arm64-v8a/libbad.so"
    val apk = archive(path to damaged, bad to damaged.copyOf(20), "lib/x86/last.so" to library())
    NativeArchive.open(apk) {}.use { zip ->
      val entries = zip.entries()
      assertEquals(listOf(ET_DYN, ET_NOT_ELF, ET_DYN), entries.map { zip.layout(it).elfType })
      assertEquals(16384, zip.layout(entries.first()).pageSize)
      assertEquals(listOf("libz.so", "liba.so", "libz.so"), zip.detail(path)?.deps)
    }
  }

  @Test
  fun duplicatePathsKeepTheCompatibleReadersChoice() = runBlocking {
    val alias = path.replace("example", "another")
    val apk = archive(path to library(), alias to library(alignment = 4096))
    val data = apk.readBytes()
    var changes = 0
    for (i in 0..data.size - alias.length) {
      if (data[i] == 'l'.code.toByte() && data.decodeToString(i, i + alias.length) == alias) {
        path.toByteArray().copyInto(data, i)
        changes++
      }
    }
    assertEquals(2, changes)
    apk.writeBytes(data)
    val expected = ZipFileCompat(apk).use { zip ->
      // Both original callers finish enumeration before opening a stream.
      // ZipFile can bind the most recently enumerated record specially.
      zip.getZipEntries().asSequence().toList().map { entry ->
        entry.name to ElfParser(zip.getInputStream(entry)).use { it.getMinPageSize() }
      }
    }
    assertEquals(listOf(path, path), expected.map { it.first })
    NativeArchive.open(apk) {}.use { zip ->
      assertEquals(expected, zip.entries().map { it.name to zip.layout(it).pageSize })
    }
  }

  @Test
  fun unicodeExtraFieldsCannotAddHideOrRetargetLibraries() = runBlocking {
    val hidden = "lib/arm64-v8a/hidden.so"
    val apk = folder.newFile()
    ZipOutputStream(apk.outputStream(), Charsets.US_ASCII).use { zip ->
      for ((raw, alias) in listOf(path to "assets/notes.txt", "assets/other.txt" to hidden)) {
        val name = alias.toByteArray()
        val unicode = ByteBuffer.allocate(9 + name.size).order(ByteOrder.LITTLE_ENDIAN)
          .putShort(0x7075).putShort((name.size + 5).toShort()).put(1)
          .putInt(CRC32().apply { update(raw.toByteArray()) }.value.toInt()).put(name)
        zip.putNextEntry(ZipEntry(raw).apply { extra = unicode.array() })
        zip.write(library())
        zip.closeEntry()
      }
    }
    NativeArchive.open(apk) {}.use { zip ->
      assertEquals(listOf(path), zip.entries().map { it.name })
      assertEquals(listOf("JNI_OnLoad"), zip.detail(path)?.entryPoints)
      assertNull(zip.detail(hidden))
    }
    Unit
  }

  @Test
  fun nonAsciiDependenciesKeepTheOriginalByteMapping() = runBlocking {
    val bytes = library()
    // The old dependency API maps each byte to one character.
    "ä".toByteArray().copyInto(bytes, 385)
    val apk = archive(path to bytes)
    val expected = ElfParser(bytes.inputStream()).use { it.parseNeededDependencies() }
    NativeArchive.open(apk) {}.use { zip ->
      assertEquals(expected, zip.detail(path)?.deps)
    }
  }

  @Test
  fun largerCompressedDetailAndStoredLayoutKeepTheSameEvidence() = runBlocking {
    val small = library()
    val large = small.copyOf(1024 * 1024 + 1)
    val apk = archive(path to small, "assets/large.so" to large)
    val expected = ElfParser(small.inputStream()).readDetail()
    NativeArchive.open(apk) {}.use { archive ->
      assertEquals(expected, archive.detail("assets/large.so"))
      assertEquals(expected, archive.detail(path))
    }
  }

  @Test
  fun pageSizeIsTheSmallestLoadAlignmentEvenWhenOffsetsAreIncongruent() = runBlocking {
    val bytes = library()
    val elf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    elf.putShort(56, 3)
    elf.putInt(176, 1).putLong(176 + 16, 4096).putLong(176 + 48, 65536)
    val apk = archive(path to bytes)
    NativeArchive.open(apk) {}.use { archive ->
      assertEquals(16384, archive.layout(archive.entries().single()).pageSize)
    }
  }

  @Test
  fun cancellationIsNotConvertedToFallbackOrNegativeEvidence() = runBlocking {
    val apk = archive(path to library())
    var cancelled = false
    NativeArchive.open(apk) { if (cancelled) throw CancellationException() }.use { zip ->
      val entry = zip.entries().single()
      cancelled = true
      assertFailsWith<CancellationException> { zip.entries() }
      assertFailsWith<CancellationException> { zip.offsets(listOf(entry)) }
      assertFailsWith<CancellationException> { zip.layout(entry) }
      assertFailsWith<CancellationException> { zip.detail(path) }
    }
    Unit
  }

  private fun archive(vararg entries: Pair<String, ByteArray>): File = folder.newFile().apply {
    ZipOutputStream(outputStream()).use { zip ->
      for ((name, data) in entries) {
        val entry = ZipEntry(name)
        if (name.startsWith("lib/")) {
          entry.method = ZipEntry.STORED
          entry.size = data.size.toLong()
          entry.crc = CRC32().apply { update(data) }.value
        }
        zip.putNextEntry(entry)
        zip.write(data)
        zip.closeEntry()
      }
    }
  }

  private fun library(alignment: Long = 16384): ByteArray {
    val elf = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN)
    elf.putInt(0, 0x464c457f)
    elf.put(4, 2).put(5, 1).put(6, 1)
    elf.putShort(16, ET_DYN.toShort()).putShort(18, 183).putInt(20, 1)
    elf.putLong(32, 64).putLong(40, 512)
    elf.putShort(52, 64).putShort(54, 56).putShort(56, 2)
    elf.putShort(58, 64).putShort(60, 3)
    // One PT_LOAD and one PT_DYNAMIC; the result is p_align, not a boolean.
    elf.putInt(64, 1).putLong(64 + 32, 1024).putLong(64 + 40, 1024).putLong(64 + 48, alignment)
    elf.putInt(120, 2).putLong(128, 256).putLong(152, 96).putLong(160, 96)
    val dynamic = listOf(1L to 9L, 1L to 1L, 1L to 9L, 5L to 384L, 10L to 32L)
    dynamic.forEachIndexed { i, (tag, value) ->
      elf.putLong(256 + i * 16, tag).putLong(264 + i * 16, value)
    }
    elf.position(385)
    elf.put("liba.so\u0000libz.so\u0000JNI_OnLoad\u0000".toByteArray())
    // String table at 384 and a defined global function in the dynamic symbols.
    elf.putInt(576 + 4, 3).putLong(576 + 24, 384).putLong(576 + 32, 32)
    elf.putInt(640 + 4, 11).putLong(640 + 24, 768).putLong(640 + 32, 24)
    elf.putInt(640 + 40, 1).putLong(640 + 56, 24)
    elf.putInt(768, 17).put(772, 0x12).putShort(774, 1)
    return elf.array()
  }
}
