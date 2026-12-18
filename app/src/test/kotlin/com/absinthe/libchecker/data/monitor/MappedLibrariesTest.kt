package com.absinthe.libchecker.data.monitor

import com.absinthe.libchecker.utils.apk.ZipDataOffsetReader
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MappedLibrariesTest {
  @get:Rule val folder = TemporaryFolder()

  private fun mapping(path: String, offset: Long = 0, mode: String = "r-xp") = "7890-ffff $mode ${offset.toString(16).padStart(8, '0')} 08:01 1234    $path"

  @Test
  fun streamsOnlyExecutableAppMappingsAcrossBufferBoundaries() {
    val stored = mapping("/data/app/com.test-a/base.apk", 16384)
    val extracted = mapping("/data/user/0/com.test/files/liba.so")
    val input = buildString {
      append("x".repeat(32751) + "\n")
      append("$stored\n")
      append(mapping("/data/app/com.test-a/base.apk", mode = "r--p") + "\n")
      append(mapping("/system/lib/libc.so") + "\n")
      append(mapping("[anon:" + "a".repeat(40000) + "]") + "\n")
      append(mapping("[anon:liba.so]") + "\n")
      append(extracted)
    }
    val reader = MappingReader()
    val mappings = mutableListOf<String>()
    reader.forEach(input.byteInputStream()) { mappings.add(it) }
    assertEquals(listOf(stored, extracted), mappings)
    reader.forEach("$stored\n".byteInputStream()) { mappings.add(it) }
    assertEquals(listOf(stored, extracted, stored), mappings)
  }

  @Test
  fun findsInteriorOffsetsInStoredSplitEntriesOnly() {
    val apk = folder.newFile("split.apk")
    val bytes = ByteArray(32768)
    ZipOutputStream(apk.outputStream()).use { zip ->
      repeat(200) {
        zip.putNextEntry(ZipEntry("assets/padding-$it").apply { comment = "not a library" })
      }
      zip.putNextEntry(ZipEntry("lib/x86/libcompressed.so"))
      zip.write(bytes)
      zip.putNextEntry(
        ZipEntry("lib/arm64-v8a/libsample.so").apply {
          method = ZipEntry.STORED
          size = bytes.size.toLong()
          crc = CRC32().apply { update(bytes) }.value
        }
      )
      zip.write(bytes)
    }
    val ranges = ZipDataOffsetReader.storedLibraries(apk)
    val range = ranges.keys.single()
    val path = "/data/app/~~a/com.test-abc/split.apk"
    var reads = 0
    val maps = MappedLibraries {
      reads++
      ranges
    }
    assertNull(maps.library(mapping(path, range.first, "r--p"), "com.test"))
    assertNull(maps.library(mapping(path, range.first), "com.other"))
    assertEquals(0, reads)
    assertEquals("libsample.so", maps.library(mapping(path, range.first + 16384), "com.test"))
    assertNull(maps.library(mapping(path, range.first - 1), "com.test"))
    assertNull(maps.library(mapping(path, range.last + 1), "com.test"))
    assertEquals(1, reads)
  }

  @Test
  fun filtersForeignMappingsAndNeverOpensPrivateApksAsRoot() {
    var reads = 0
    val maps = MappedLibraries {
      reads++
      emptyMap()
    }
    assertEquals("liba.so", maps.library(mapping("/data/app/com.test-X/lib/arm64/liba.so"), "com.test"))
    assertEquals("libb.so", maps.library(mapping("/data/user/0/com.test/files/libb.so"), "com.test"))
    for (path in listOf("/data/user/0/com.test/plugin.apk", "/system/lib/liba.so", "/data/app/com.other-X/lib/liba.so", "/data/user/0/com.test/liba.so (deleted)")) {
      assertNull(maps.library(mapping(path), "com.test"))
    }
    assertEquals(0, reads)
  }
}
