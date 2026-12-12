package com.absinthe.libchecker.utils.dex

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef
import com.android.tools.smali.dexlib2.immutable.ImmutableDexFile
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DexStatsCollectorTest {

  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun countsFromHeaderWithoutReadingDexBodyAndRejectsInvalidBounds() {
    val dex = createDex("Lcom/example/HeaderOnly;")
    val input = dex.inputStream()
    assertEquals(1, StreamingDexClassScanner.countClasses(input, dex.size.toLong()))
    assertEquals(dex.size - 112, input.available())
    assertThrows(IOException::class.java) {
      StreamingDexClassScanner.countClasses(dex.copyOf(111).inputStream(), dex.size.toLong())
    }
    assertThrows(IOException::class.java) {
      StreamingDexClassScanner.countClasses(dex.inputStream(), 112)
    }
    val invalid = dex.copyOf()
    ByteBuffer.wrap(invalid).order(ByteOrder.LITTLE_ENDIAN).putInt(0x60, Int.MAX_VALUE)
    assertThrows(IOException::class.java) {
      StreamingDexClassScanner.countClasses(invalid.inputStream(), invalid.size.toLong())
    }
  }

  @Test
  fun collectsRootDexAndResourcesAcrossBaseAndSplits() {
    val baseDex = createDex("Lcom/example/Base;")
    val splitDex = createDex("Lcom/example/Feature;")
    val base = createArchive(
      "base.apk",
      mapOf(
        "classes.dex" to baseDex,
        "resources.arsc" to byteArrayOf(1, 2, 3, 4)
      )
    )
    val split = createArchive(
      "feature.apk",
      mapOf(
        "classes.dex" to splitDex,
        "resources.arsc" to byteArrayOf(1, 2, 3, 4, 5)
      )
    )

    val stats = DexStatsCollector.collect(
      listOf(
        DexStatsCollector.DexSource("base", base.path),
        DexStatsCollector.DexSource("split:feature", split.path)
      )
    )

    assertEquals(
      listOf("base/classes.dex", "split:feature/classes.dex"),
      stats.entries.map(DexEntryInfo::name)
    )
    assertEquals(listOf(baseDex.size.toLong(), splitDex.size.toLong()), stats.entries.map(DexEntryInfo::size))
    assertEquals(listOf(1, 1), stats.entries.map(DexEntryInfo::classCount))
    assertTrue(stats.isDexComplete)
    assertTrue(stats.isResourceComplete)
    assertEquals(9L, stats.resourcesSize)
  }

  @Test
  fun installedDirectoryMatchesZipReaderForStoredAndCompressedDex() {
    val bytes = createDex("Lcom/example/Stored;")
    val file = temporaryFolder.newFile("installed.apk")
    ZipOutputStream(file.outputStream()).use { output ->
      val stored = ZipEntry("classes.dex").apply {
        method = ZipEntry.STORED
        extra = byteArrayOf(0x35, 0xd9.toByte(), 2, 0, 4, 0)
        size = bytes.size.toLong()
        crc = CRC32().apply { update(bytes) }.value
      }
      output.putNextEntry(stored)
      output.write(bytes)
      for (name in listOf("classes2.dex", "assets/classes3.dex", "resources.arsc", "lib/x86/libtest.so")) {
        output.putNextEntry(ZipEntry(name))
        output.write(bytes)
      }
    }
    val source = DexStatsCollector.DexSource("base", file.path, installed = true)
    val index = checkNotNull(InstalledApkDirectory.read(source, 2))
    val expected = DexStatsCollector.collect(file.path)
    assertEquals(expected.entries, index.dex)
    assertEquals(expected.resourceEntries, index.resources)
    assertEquals(listOf("lib/x86/libtest.so" to bytes.size.toLong()), checkNotNull(index.libraries).map { it.name to it.size })
    assertNull(InstalledApkDirectory.read(source, 1))
  }

  @Test
  fun installedDirectoryFallsBackForZipCommentsAndKeepsPartialDexStatus() {
    val file = temporaryFolder.newFile("commented.apk")
    ZipOutputStream(file.outputStream()).use { output ->
      output.setComment("comment")
      output.putNextEntry(ZipEntry("classes.dex"))
      output.write(byteArrayOf(1))
      output.putNextEntry(ZipEntry("resources.arsc"))
      output.write(byteArrayOf(2))
    }
    val source = DexStatsCollector.DexSource("base", file.path, installed = true)
    assertNull(InstalledApkDirectory.read(source, 1))
    val actual = DexStatsCollector.collect(listOf(source), mutableMapOf())
    assertEquals(DexStatsCollector.collect(file.path), actual)
    assertTrue(!actual.isDexComplete && actual.isResourceComplete)
  }

  @Test
  fun directoryResourceAliasUsesZipFileLookupSemantics() {
    val file = createArchive("resource-dir.apk", mapOf("resources.arsc/" to byteArrayOf()))
    val source = DexStatsCollector.DexSource("base", file.path, installed = true)
    assertNull(InstalledApkDirectory.read(source, 1))
    assertEquals(DexStatsCollector.collect(file.path), DexStatsCollector.collect(listOf(source), mutableMapOf()))
  }

  @Test
  fun delegatesNonAsciiDirectoryNamesToTheExistingReader() {
    val file = createArchive("localized.apk", mapOf("assets/示例.txt" to byteArrayOf(1), "resources.arsc" to byteArrayOf(2)))
    val source = DexStatsCollector.DexSource("base", file.path, installed = true)
    assertNull(InstalledApkDirectory.read(source, 1))
    assertEquals(DexStatsCollector.collect(file.path), DexStatsCollector.collect(listOf(source), mutableMapOf()))
  }

  @Test
  fun detectsSameSizeDexContentChanges() {
    val oldDex = createDex("Lcom/example/Old;")
    val newDex = createDex("Lcom/example/New;")
    assertEquals(oldDex.size, newDex.size)
    val oldArchive = createArchive(
      "old-dex.apk",
      mapOf("classes.dex" to oldDex)
    )
    val newArchive = createArchive(
      "new-dex.apk",
      mapOf("classes.dex" to newDex)
    )

    val oldStats = DexStatsCollector.collect(oldArchive.path)
    val newStats = DexStatsCollector.collect(newArchive.path)

    assertNotEquals(oldStats.entries, newStats.entries)
  }

  @Test
  fun detectsSameSizeResourceContentChanges() {
    val oldArchive = createArchive(
      "old-resources.apk",
      mapOf("resources.arsc" to byteArrayOf(1, 2, 3))
    )
    val newArchive = createArchive(
      "new-resources.apk",
      mapOf("resources.arsc" to byteArrayOf(3, 2, 1))
    )

    val oldStats = DexStatsCollector.collect(oldArchive.path)
    val newStats = DexStatsCollector.collect(newArchive.path)

    assertNotEquals(oldStats, newStats)
  }

  @Test
  fun malformedDexDoesNotDiscardResourceStats() {
    val archive = createArchive(
      "malformed-dex.apk",
      mapOf(
        "classes.dex" to byteArrayOf(1, 2, 3),
        "resources.arsc" to byteArrayOf(4, 5, 6)
      )
    )

    val stats = DexStatsCollector.collect(archive.path)

    assertTrue(stats.entries.isEmpty())
    assertFalse(stats.limitExceeded)
    assertTrue(stats.isDexComplete.not())
    assertTrue(stats.isResourceComplete)
    assertEquals(3L, stats.resourcesSize)
    assertEquals(listOf("base/resources.arsc"), stats.resourceEntries.map(ResourceEntryInfo::name))
  }

  @Test
  fun ignoresNestedDexEntries() {
    val archive = createArchive(
      "nested.apk",
      mapOf("assets/classes.dex" to byteArrayOf(1, 2, 3))
    )

    val stats = DexStatsCollector.collect(archive.path)

    assertTrue(stats.entries.isEmpty())
  }

  @Test
  fun rejectsArchivesWithTooManyDexEntries() {
    val dex = createDex("Lcom/example/TooMany;")
    val entries = (1..101).associate { index ->
      "classes$index.dex" to dex
    }
    val archive = createArchive("many.apk", entries + ("resources.arsc" to byteArrayOf(1)))
    for (installed in listOf(false, true)) {
      val stats = DexStatsCollector.collect(listOf(DexStatsCollector.DexSource("base", archive.path, installed)))
      assertTrue(stats.limitExceeded)
      assertFalse(stats.isDexComplete)
      assertTrue(stats.isResourceComplete)
      assertEquals(1L, stats.resourcesSize)
    }
  }

  @Test
  fun sourceLimitIsNotAnUnreadableArchiveOrCancellation() {
    val empty = createArchive("empty.apk", emptyMap())
    val sources = List(65) { DexStatsCollector.DexSource("split:s$it", empty.path) }
    assertFalse(DexStatsCollector.collect(sources.take(64)).limitExceeded)
    assertTrue(DexStatsCollector.collect(sources).limitExceeded)
    val missing = DexStatsCollector.collect(File(temporaryFolder.root, "missing.apk").path)
    assertFalse(missing.isDexComplete || missing.isResourceComplete || missing.limitExceeded)
    val cancelled = object : AbstractList<DexStatsCollector.DexSource>() {
      override val size = 1
      override fun get(index: Int): DexStatsCollector.DexSource = throw CancellationException()
    }
    assertThrows(CancellationException::class.java) { DexStatsCollector.collect(cancelled) }
  }

  @Test
  fun totalDexBudgetAcrossValidSourcesPreservesResourceStatistics() {
    // Reuse one compressed fixture under distinct split names, not a half-gigabyte allocation.
    val dex = createDex("Lcom/example/Large;").copyOf(9 * 1024 * 1024)
    val archive = createArchive("large.apk", mapOf("classes.dex" to dex, "resources.arsc" to byteArrayOf(1)))
    val sources = List(57) { DexStatsCollector.DexSource("split:s$it", archive.path, installed = true) }
    val below = DexStatsCollector.collect(sources.dropLast(1))
    assertTrue(below.isDexComplete && !below.limitExceeded)
    val over = DexStatsCollector.collect(sources)
    assertTrue(over.limitExceeded && !over.isDexComplete)
    assertTrue(over.isResourceComplete)
    assertEquals(57L, over.resourcesSize)
  }

  @Test
  fun oversizedResourceNamesKeepTheDexProjection() {
    val archive = createArchive(
      "long-source.apk",
      mapOf("classes.dex" to createDex("Lcom/example/LongSource;"), "resources.arsc" to byteArrayOf(1))
    )
    // The DEX name is exactly 256 characters, the resource name is longer.
    val source = DexStatsCollector.DexSource("split:" + "x".repeat(238), archive.path)
    val stats = DexStatsCollector.collect(listOf(source))
    assertTrue(stats.limitExceeded && !stats.isResourceComplete)
    assertTrue(stats.isDexComplete)
    assertEquals(1, stats.entries.single().classCount)
  }

  @Test
  fun checksExactEncodedLengthWhenTheConservativeBoundIsTooLarge() {
    val dex = createDex("Lcom/example/SizeBoundary;")
    val file = createArchive("many-valid.apk", (1..90).associate { "classes$it.dex" to dex })
    fun collectWithName(name: String) = DexStatsCollector.collect(listOf(DexStatsCollector.DexSource("split:$name", file.path)))
    assertTrue(collectWithName("a".repeat(150)).isDexComplete)
    val escaped = collectWithName("\u0001".repeat(150))
    assertTrue(escaped.limitExceeded && !escaped.isDexComplete)
  }

  @Test
  fun libraryIndexBudgetIsSharedWithCompatibilityReadsAcrossSplits() {
    val half = InstalledApkDirectory.MAX_INDEXED_LIBRARIES / 2
    val full = (1..half).associate { "lib/x86/lib$it.so" to byteArrayOf(1) }
    val base = createArchive("base.apk", full)
    val split = createArchive("split.apk", full + ("assets/中文" to byteArrayOf(1)) + ("resources.arsc" to byteArrayOf(1)))
    val extra = createArchive("extra.apk", mapOf("lib/x86/one.so" to byteArrayOf(2), "assets/中文" to byteArrayOf(2)))
    val sources = listOf(
      DexStatsCollector.DexSource("base", base.path, true),
      DexStatsCollector.DexSource("split:feature", split.path, true)
    )
    val atLimit = mutableMapOf<String, List<ZipEntry>>()
    DexStatsCollector.collect(sources, atLimit)
    assertEquals(2 * half, atLimit.values.sumOf { it.size })
    val plain = createArchive("plain-extra.apk", mapOf("lib/x86/one.so" to byteArrayOf(2)))
    for ((last, installed) in listOf(extra to true, plain to true, extra to false)) {
      val over = (sources + DexStatsCollector.DexSource("split:extra", last.path)).map { it.copy(installed = installed) }
      val indexed = mutableMapOf<String, List<ZipEntry>>()
      val stats = DexStatsCollector.collect(over, indexed)
      assertEquals(DexStatsCollector.collect(over.map { it.copy(installed = false) }), stats)
      assertTrue(stats.isDexComplete && stats.isResourceComplete)
      assertFalse(stats.limitExceeded)
      assertEquals(1L, stats.resourcesSize)
      assertTrue(indexed.isEmpty())
    }
  }

  @Test
  fun readsSelectedEntriesAfterMultipleDirectoryWindows() {
    val dex = createDex("Lcom/example/Window;")
    val file = createArchive(
      "window.apk",
      buildMap {
        repeat(1000) { put("assets/unused-$it.png", byteArrayOf(1)) }
        put("classes.dex", dex)
        put("resources.arsc", byteArrayOf(2))
        put("lib/x86/libtail.so", byteArrayOf(3))
      }
    )
    val source = DexStatsCollector.DexSource("base", file.path, installed = true)
    val index = checkNotNull(InstalledApkDirectory.read(source, 1))
    val reference = DexStatsCollector.collect(file.path)
    assertEquals(reference.entries, index.dex)
    assertEquals(reference.resourceEntries, index.resources)
    assertEquals("lib/x86/libtail.so", checkNotNull(index.libraries).single().name)
  }

  @Test
  fun rejectsTooManyDexEntriesAcrossSources() {
    val dex = createDex("Lcom/example/AcrossSplits;")
    val first = createArchive(
      "first.apk",
      (1..60).associate { index -> "classes$index.dex" to dex }
    )
    val second = createArchive(
      "second.apk",
      (61..101).associate { index -> "classes$index.dex" to dex }
    )

    val stats = DexStatsCollector.collect(
      listOf(
        DexStatsCollector.DexSource("base", first.path),
        DexStatsCollector.DexSource("split:second", second.path)
      )
    )

    assertEquals(DexStatsCollector.DexStats(emptyList(), emptyList(), false, true, limitExceeded = true), stats)
  }

  @Test
  fun rejectsDexEntryNamesThatCannotBeRestored() {
    val archive = createArchive(
      "long-name.apk",
      mapOf(
        "classes${"1".repeat(300)}.dex" to createDex("Lcom/example/LongName;"),
        "resources.arsc" to byteArrayOf(1, 2, 3)
      )
    )

    val stats = DexStatsCollector.collect(archive.path)

    assertTrue(stats.entries.isEmpty())
    assertTrue(stats.isDexComplete.not())
    assertTrue(stats.isResourceComplete)
    assertTrue(stats.limitExceeded)
  }

  @Test
  fun usesDeclaredSplitNameInsteadOfArchiveFileName() {
    val base = createArchive("stable-base.apk", mapOf("classes.dex" to createDex("Lcom/example/Base;")))
    val split = createArchive(
      "renamed-physical-file.apk",
      mapOf("classes.dex" to createDex("Lcom/example/Feature;"))
    )
    val packageInfo = PackageInfo().apply {
      splitNames = arrayOf("feature")
      applicationInfo = ApplicationInfo().apply {
        sourceDir = base.path
        splitSourceDirs = arrayOf(split.path)
        enabled = true
      }
    }

    val stats = DexStatsCollector.collect(packageInfo)

    assertEquals(
      listOf("base/classes.dex", "split:feature/classes.dex"),
      stats.entries.map(DexEntryInfo::name)
    )
  }

  @Test
  fun collectsCompatibilityResolvedSplitsForFrozenPackage() {
    val base = createArchive("base.apk", mapOf("classes.dex" to createDex("Lcom/example/Base;")))
    createArchive(
      "split_feature.apk",
      mapOf("classes.dex" to createDex("Lcom/example/Feature;"))
    )
    val packageInfo = PackageInfo().apply {
      applicationInfo = ApplicationInfo().apply {
        sourceDir = base.path
        enabled = false
      }
    }

    val stats = DexStatsCollector.collect(packageInfo)

    assertEquals(
      listOf("base/classes.dex", "split:split_feature/classes.dex"),
      stats.entries.map(DexEntryInfo::name)
    )
  }

  private fun createArchive(
    name: String,
    entries: Map<String, ByteArray>
  ): File {
    val file = temporaryFolder.newFile(name)
    ZipOutputStream(file.outputStream()).use { output ->
      for ((entryName, content) in entries) {
        output.putNextEntry(ZipEntry(entryName))
        output.write(content)
        output.closeEntry()
      }
    }
    return file
  }

  private fun createDex(className: String): ByteArray {
    val dexFile = temporaryFolder.newFile("${className.hashCode()}.dex")
    val classDef = ImmutableClassDef(
      className,
      0x1,
      "Ljava/lang/Object;",
      null,
      null,
      null,
      null,
      null
    )
    DexPool.writeTo(
      dexFile.path,
      ImmutableDexFile(Opcodes.getDefault(), listOf(classDef))
    )
    return dexFile.readBytes()
  }
}
