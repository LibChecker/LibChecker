package com.absinthe.libchecker.utils.apk.locale

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import java.io.EOFException
import java.io.FilterInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.BitSet
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocaleResourceTableTest {
  @get:Rule val temporary = TemporaryFolder()

  @Test
  fun largeStoredTableSkipsUnusedStringsAndResolvesAliasesFromTheSameArchive() {
    val name = "default-language"
    val original = temporary.newFile("original.apk")
    checkNotNull(javaClass.getResourceAsStream("/packaged-languages/$name.zip")).use { input ->
      original.outputStream().use { input.copyTo(it) }
    }
    val padded = temporary.newFile("padded.apk")
    ZipFileCompat(original).use { source ->
      ZipOutputStream(padded.outputStream()).use { zip ->
        for (entry in source.getZipEntries()) {
          val bytes = source.getInputStream(entry).use { it.readBytes() }
          if (entry.name == "resources.arsc") {
            // Extend only the global string pool. Package-relative offsets stay
            // unchanged and the package name now straddles a 64 KiB page.
            val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val pkg = 12 + header.getInt(16)
            val padding = 1024 * 1024 - 24 - pkg
            header.putInt(4, bytes.size + padding)
            header.putInt(16, header.getInt(16) + padding)
            val table = bytes.copyOf(pkg) + ByteArray(padding) + bytes.copyOfRange(pkg, bytes.size)
            zip.putNextEntry(
              ZipEntry(entry.name).apply {
                method = ZipEntry.STORED
                size = table.size.toLong()
                crc = CRC32().apply { update(table) }.value
              }
            )
            zip.write(table)
          } else {
            zip.putNextEntry(ZipEntry(entry.name))
            zip.write(bytes)
          }
          zip.closeEntry()
        }
      }
    }
    val owner = "test.packaged.languages"
    val expected = PackagedLanguageScanner.scanPaths(owner, original.path, emptyList())
    assertEquals("en-US", expected.defaultLanguageTag)
    assertEquals(expected, PackagedLanguageScanner.scanPaths(owner, padded.path, emptyList()))
    ZipFileCompat(padded).use { zip ->
      var read = 0
      val counted = object : IZipFile by zip {
        override fun getInputStream(entry: ZipEntry) = object : FilterInputStream(zip.getInputStream(entry)) {
          override fun read(buffer: ByteArray, offset: Int, length: Int): Int = super.read(buffer, offset, length).also {
            if (it > 0) read += it
          }
        }
      }
      ResourceTableInput.open(counted, requireNotNull(zip.getEntry("resources.arsc"))) {}.use {
        val parsed = LocaleResourceTable.read(it, padded.path) {}
        assertTrue(parsed.locales.contains("fr"))
      }
      assertTrue("Read $read bytes", read in 1..256 * 1024)
    }
  }

  @Test
  fun pageEdgesAndRepeatedRewindsMatchDenseReadsAndTruncationIsNotSkipped() {
    val page = 65536
    val bytes = ByteArray(page * 12 + 5) { (it * 3 + it / page).toByte() }
    val entry = ZipEntry("resources.arsc").apply {
      method = ZipEntry.STORED
      size = bytes.size.toLong()
    }
    val zip = object : IZipFile {
      override fun getInputStream(entry: ZipEntry) = bytes.inputStream()
      override fun getEntry(name: String) = entry
      override fun getZipEntries() = error("No enumeration expected")
      override fun close() = error("Borrowed ZIP closed")
    }
    val expected = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    ResourceTableInput.open(zip, entry) {}.use { input ->
      repeat(12) {
        for (i in 12 downTo 1) {
          val p = i * page - 1
          assertEquals(expected.getInt(p), input.int(p))
          assertEquals(expected.getShort(p).toInt() and 65535, input.u16(p))
          assertEquals(String(bytes, p, 6, Charsets.UTF_16LE), input.string(p, 6, Charsets.UTF_16LE))
        }
      }
      input.verifyEnd()
    }
    assertThrows(CancellationException::class.java) {
      ResourceTableInput.open(zip, entry) { throw CancellationException() }.use { it.int(page * 5) }
    }
    entry.size++
    assertThrows(EOFException::class.java) {
      ResourceTableInput.open(zip, entry) {}.use {
        it.int(0)
        it.verifyEnd()
      }
    }
  }

  @Test
  fun scannerFollowsBaseAliasIntoOnlyTheValidatedSplitThatOwnsTheCompiledXml() {
    fun fixtureEntry(member: String, name: String): ByteArray = ZipInputStream(checkNotNull(javaClass.getResourceAsStream("/packaged-languages/$member.zip"))).use { input ->
      while (checkNotNull(input.nextEntry).name != name) input.closeEntry()
      input.readBytes()
    }
    fun member(name: String, arsc: ByteArray, vararg extras: Pair<String, ByteArray>) = temporary.newFile("$name.apk").also { file ->
      ZipOutputStream(file.outputStream()).use { zip ->
        for ((entry, bytes) in listOf("AndroidManifest.xml" to fixtureEntry(name, "AndroidManifest.xml"), "resources.arsc" to arsc) + extras) {
          zip.putNextEntry(ZipEntry(entry))
          zip.write(bytes)
          zip.closeEntry()
        }
      }
    }
    // The real fixture manifest references 0x7f030000. Only the matching split owns the aliased file.
    val base = member("base", table(type(1, 0, 0), type(2, 0, 2, valueType = 1, value = 0x7f030001), typeOffset = 1))
    val config = fixtureEntry("base", "res/xml/declared_languages.xml")
    val split = member("canada", table(type(2, 1, 1, language = "fr", compact = true), typeOffset = 1), "res/q.xml" to config)
    val owner = "test.packaged.languages"
    assertTrue(PackagedLanguageScanner.scanPaths(owner, base.path, emptyList()).declarationsIncomplete)
    val found = PackagedLanguageScanner.scanPaths(owner, base.path, listOf(split.path))
    assertFalse(found.incomplete)
    assertFalse(found.declarationsIncomplete)
    assertTrue(found.languages.contains(PackagedLanguageRow("it", null)))
    assertTrue(found.languages.contains(PackagedLanguageRow("fr", 0)))
    assertEquals(1, found.defaultStringCount)
    assertEquals(1, found.defaultOnlyStringCount)
    assertEquals(0, found.coverageStringCount)
  }

  @Test
  fun resolvesXmlAliasesAcrossConfigurationsButDoesNotLoseStringsOnAnUnreadableDeclaration() {
    val string = type(1, 0, 0)
    val target = type(2, 4, 1, compact = true)
    val config = type(2, 3, 2, valueType = 1, value = 0x7f070004)
    val id = 0x7f070003
    val base = LocaleResourceTable.read(table(string, config), "base.apk")
    val split = LocaleResourceTable.read(table(target), "split.apk")
    val files = mutableSetOf<LocaleConfigIndex.File>()
    assertFalse(base.xml.resolve(id, files))
    base.xml.merge(split.xml)
    assertTrue(base.xml.resolve(id, files))
    assertEquals(setOf(LocaleConfigIndex.File("split.apk", "res/q.xml")), files)

    val cycle = type(2, 4, 1, language = "fr", valueType = 1, value = id)
    val invalidPool = type(2, 4, 0, language = "ja", value = Int.MAX_VALUE)
    val partial = LocaleResourceTable.read(table(string, target, cycle, invalidPool), "second.apk")
    base.xml.merge(partial.xml)
    assertFalse(base.xml.resolve(id, files))
    assertEquals(setOf(LocaleConfigIndex.File("split.apk", "res/q.xml"), LocaleConfigIndex.File("second.apk", "res/q.xml")), files)
    assertEquals(base.stringKeys, partial.stringKeys)
  }

  @Test
  fun normalizesConfigurationEncodingsWithoutMergingLocalesOrLosingSparseIds() {
    val dense = type(typeId = 1, entryId = 11, flags = 0)
    val sparse = type(typeId = 1, entryId = 11, flags = 1, language = "zh", script = "Hant")
    val offset16 = type(typeId = 1, entryId = 2, flags = 2, language = "zh", region = "TW")
    val compiledAlias = type(typeId = 1, entryId = 8, flags = 2, language = "in", region = "ID", valueType = 1, value = 9)
    val nullAlias = type(typeId = 1, entryId = 7, flags = 0, language = "in", region = "ID", valueType = 1, value = 0)
    val compactXml = type(typeId = 2, entryId = 3, flags = 1, language = "fil", region = "419", compact = true)
    val result = LocaleResourceTable.read(table(dense, sparse, offset16, compiledAlias, nullAlias, compactXml), "base")

    assertEquals(setOf("zh-Hant", "zh-TW", "id-ID", "fil-419"), result.locales)
    val files = mutableSetOf<LocaleConfigIndex.File>()
    assertTrue(result.xml.resolve(0x7f070003, files))
    assertEquals(setOf(LocaleConfigIndex.File("base", "res/q.xml")), files)
    val strings = LocaleResourceTable.ResourceType("sample", 6)
    assertEquals(bit(11), result.stringKeys.getValue("").getValue(strings))
    assertEquals(bit(11), result.stringKeys.getValue("zh-Hant").getValue(strings))
    assertEquals(bit(2), result.stringKeys.getValue("zh-TW").getValue(strings))
    assertEquals(bit(8), result.stringKeys.getValue("id-ID").getValue(strings))
    assertEquals(null, result.stringKeys["fil-419"])
  }

  @Test
  fun readsOnlyRequestedTagValuesAndAliasesRegardlessOfEntryEncoding() {
    val prefix = 0x7f060000
    val arsc = table(
      type(1, 17, 0, value = 1),
      type(1, 17, 2, language = "fr", compact = true, value = 2),
      type(1, 9, 1, valueType = 1, value = prefix or 17),
      type(1, 3, 2, valueType = 1, value = 0),
      type(1, 4, 1, value = 0),
      type(2, 17, 1)
    )
    val found = mutableSetOf<Triple<Int, String?, Int?>>()
    LocaleResourceTable.readStringValues(arsc, setOf(prefix or 17, prefix or 9, prefix or 3, prefix or 18, 0x7f070011), {}) { id, text, alias ->
      found.add(Triple(id, text, alias))
    }
    assertEquals(
      setOf(Triple(prefix or 17, "fr", null), Triple(prefix or 17, "it", null), Triple(prefix or 9, null, prefix or 17), Triple(prefix or 3, null, null)),
      found
    )
  }

  @Test
  fun rejectsTruncatedChunksAndOutOfChunkEntriesRatherThanReportingPartialCoverage() {
    val data = type(typeId = 1, entryId = 0, flags = 0)
    val good = table(data)
    assertThrows(IllegalArgumentException::class.java) { LocaleResourceTable.read(good.copyOf(good.size - 1), null) }
    ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).putInt(84, Int.MAX_VALUE)
    assertThrows(IllegalArgumentException::class.java) { LocaleResourceTable.read(table(data), null) }
    assertThrows(IllegalStateException::class.java) { LocaleResourceTable.read(good, null) { error("cancelled") } }
  }

  private fun bit(i: Int) = BitSet().apply { set(i) }

  private fun chunk(type: Int, header: Int, size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply {
    putShort(0, type.toShort())
    putShort(2, header.toShort())
    putInt(4, size)
  }

  private fun pool(vararg strings: String): ByteArray {
    val start = 28 + 4 * strings.size
    val payload = strings.map { byteArrayOf(it.length.toByte(), it.length.toByte()) + it.toByteArray() + 0.toByte() }
    val size = (start + payload.sumOf { it.size } + 3) and -4
    return chunk(1, 28, size).apply {
      putInt(8, strings.size)
      putInt(16, 0x100)
      putInt(20, start)
      position(start)
      payload.forEachIndexed { i, b ->
        putInt(28 + i * 4, position() - start)
        put(b)
      }
    }.array()
  }

  private fun table(vararg types: ByteArray, typeOffset: Int = 5): ByteArray {
    val globalPool = pool("res/q.xml", "fr", "it")
    val typePool = pool("string", "xml")
    val pkg = chunk(0x0200, 288, 288 + typePool.size + types.sumOf { it.size }).apply {
      putInt(8, 0x7f)
      position(12)
      put("sample".toByteArray(Charsets.UTF_16LE))
      putInt(268, 288)
      putInt(284, typeOffset)
      position(288)
      put(typePool)
      types.forEach { put(it) }
    }.array()
    return chunk(2, 12, 12 + globalPool.size + pkg.size).apply {
      putInt(8, 1)
      position(12)
      put(globalPool)
      put(pkg)
    }.array()
  }

  private fun type(
    typeId: Int,
    entryId: Int,
    flags: Int,
    language: String = "",
    region: String = "",
    script: String = "",
    valueType: Int = 3,
    value: Int = 0,
    compact: Boolean = false
  ): ByteArray {
    val count = if (flags == 1) 1 else entryId + 1
    val data = (84 + count * (if (flags == 2) 2 else 4) + 3) and -4
    return chunk(0x0201, 84, data + (if (compact) 8 else 16)).apply {
      put(8, typeId.toByte())
      put(9, flags.toByte())
      putInt(12, count)
      putInt(16, data)
      putInt(20, 64)
      position(28)
      put(if (language == "fil") byteArrayOf(0xad.toByte(), 5) else language.toByteArray())
      position(30)
      put(if (region == "419") byteArrayOf(0xa4.toByte(), 0x24) else region.toByteArray())
      position(56)
      put(script.toByteArray())
      position(84)
      when (flags) {
        0 -> {
          repeat(entryId) { putInt(-1) }
          putInt(0)
        }

        1 -> {
          putShort(entryId.toShort())
          putShort(0)
        }

        2 -> {
          repeat(entryId) { putShort(-1) }
          putShort(0)
        }
      }
      if (compact) {
        putShort(data + 2, ((valueType shl 8) or 8).toShort())
        putInt(data + 4, value)
      } else {
        putShort(data, 8)
        putShort(data + 8, 8)
        put(data + 11, valueType.toByte())
        putInt(data + 12, value)
      }
    }.array()
  }
}
