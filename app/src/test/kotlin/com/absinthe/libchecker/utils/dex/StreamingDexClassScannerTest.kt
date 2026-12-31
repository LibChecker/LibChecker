package com.absinthe.libchecker.utils.dex

import com.absinthe.libchecker.fixtures.TestClass
import com.absinthe.libchecker.fixtures.testDex
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class StreamingDexClassScannerTest {

  @Test
  fun emptyQueriesDoNotReadTheStreamAndEmptyStringsStopAtTheHeader() {
    val empty = ByteArray(0).inputStream()
    assertTrue(StreamingDexClassScanner.findClasses(empty, emptyList()).isEmpty())
    val skipped = StreamingDexClassScanner.findStringMatches(empty, emptyList())
    assertTrue(skipped.matches.isEmpty())
    assertEquals(0, skipped.bytesRead)
    val dex = createDex41("Lsample;")
    dex.writeIntLe(STRING_IDS_SIZE_OFFSET, 0)
    dex.writeIntLe(STRING_IDS_OFFSET_OFFSET, 0)
    val result = StreamingDexClassScanner.findStringMatches(dex.inputStream(), listOf("Lsample;"))
    assertTrue(result.matches.isEmpty())
    assertEquals(DEX_CONTAINER_HEADER_SIZE, result.bytesRead)
  }

  @Test
  fun invalidTableIndicesDoNotTurnStringHitsIntoDefinedClasses() {
    val name = "Lsample;"
    for (table in listOf(DEX_CONTAINER_HEADER_SIZE + UINT_SIZE, DEX_CONTAINER_HEADER_SIZE + 2 * UINT_SIZE)) {
      for (index in listOf(-1, 1)) {
        val dex = createDex41(name)
        dex.writeIntLe(table, index)
        assertFailsWith<IOException> { StreamingDexClassScanner.findClasses(dex.inputStream(), listOf(name)) }
        assertEquals(listOf(name), StreamingDexClassScanner.findStringMatches(dex.inputStream(), listOf(name)).matches)
      }
    }
  }

  @Test
  fun outOfBoundsStringDataIsNeitherAClassNorAConfirmedMiss() {
    val dex = createDex41("Lsample;")
    for (offset in listOf(0, dex.size)) {
      dex.writeIntLe(DEX_CONTAINER_HEADER_SIZE, offset)
      assertFailsWith<IOException> { StreamingDexClassScanner.findClasses(dex.inputStream(), listOf("Lmissing;")) }
      assertFailsWith<IOException> { StreamingDexClassScanner.findStringMatches(dex.inputStream(), listOf("missing")) }
    }
  }

  @Test
  fun obfuscatedInnerClassesMatchOnlyTheirExactPackageBoundary() {
    val descriptors = listOf("La/b\$1;", "La/b\$c;", "Laa/b;", "La/工具;")
    val dex = createDex(
      *descriptors.map {
        TestClass(it, "Lmissing/Parent;")
      }.toTypedArray()
    )
    val found = StreamingDexClassScanner.findClasses(
      dex.inputStream(),
      listOf("La/*", "La/b;", "La/b\$1;", "La/工具;", "Laaa/*", "Lmissing/*"),
      entrySize = dex.size.toLong()
    )
    assertEquals(setOf("La/*", "La/b\$1;", "La/工具;"), found.toSet())
  }

  @Test
  fun reusesDescriptorStorageAcrossLongShortAndUnicodeNames() {
    val longName = "La/${"x".repeat(512)};"
    val dex = createDex(
      *listOf(longName, "Lb;", "L工具/类;").map {
        TestClass(it, "Ljava/lang/Object;")
      }.toTypedArray()
    )
    val patterns = listOf(longName, "Lb;", "Lb;x*", "L工具/*", "*")
    assertEquals(
      listOf(longName, "Lb;", "L工具/*", "*"),
      StreamingDexClassScanner.findClasses(dex.inputStream(), patterns)
    )
  }

  @Test
  fun findsDefinedExactAndPrefixClassesButNotReferencedTypes() {
    val dex = createDex(
      TestClass("Lcom/example/Defined;", "Lcom/reference/Only;")
    )

    val found = StreamingDexClassScanner.findClasses(
      dex.inputStream(),
      listOf(
        "Lcom/example/Defined;",
        "Lcom/example/*",
        "Lcom/reference/Only;"
      ),
      entrySize = dex.size.toLong()
    )

    assertEquals(listOf("Lcom/example/Defined;", "Lcom/example/*"), found)
  }

  @Test
  fun stopsReadingAfterARequestedClassIsFound() {
    val dex = createDex(
      TestClass("Lcom/example/Defined;", "Ljava/lang/Object;")
    )
    val paddedDex = dex + ByteArray(8 * 1024 * 1024)
    val input = CountingInputStream(ByteArrayInputStream(paddedDex))

    val found = StreamingDexClassScanner.findClasses(
      input,
      listOf("Lcom/example/Defined;"),
      hasAny = true,
      entrySize = paddedDex.size.toLong()
    )

    assertEquals(listOf("Lcom/example/Defined;"), found)
    assertTrue(input.bytesRead < 1024 * 1024)
  }

  @Test
  fun returnsEmptyForDexWithoutDefinedClasses() {
    val dex = createDex()

    val found = StreamingDexClassScanner.findClasses(
      dex.inputStream(),
      listOf("Lcom/example/Missing;"),
      entrySize = dex.size.toLong()
    )

    assertTrue(found.isEmpty())
  }

  @Test
  fun findsExactStringEvidenceWithoutTreatingItAsDefinedClasses() {
    val dex = createDex(classWithStringConstants(KOTLIN_RUNTIME_MARKERS))

    val definedClasses = StreamingDexClassScanner.findClasses(
      dex.inputStream(),
      listOf("Lkotlin/*", "Lkotlinx/*"),
      hasAny = true,
      entrySize = dex.size.toLong()
    )
    val foundStrings = StreamingDexClassScanner.findStringMatches(
      dex.inputStream(),
      KOTLIN_RUNTIME_MARKERS + "kotlin.decoy.Missing",
      stopAfterMatches = KOTLIN_RUNTIME_MARKERS.size,
      entrySize = dex.size.toLong()
    ).matches

    assertTrue(definedClasses.isEmpty())
    assertEquals(KOTLIN_RUNTIME_MARKERS, foundStrings)
  }

  @Test
  fun stoppingStringProbeStillVisitsLaterClassDefinitionsInTheSameDex() {
    val dex = createDex(
      classWithStringConstants(listOf("!before", "tail")),
      TestClass("Lkotlin/Defined;", "Ljava/lang/Object;"),
      TestClass("Lz/Other;", "Ljava/lang/Object;")
    )
    val probe = StreamingDexClassScanner.StringPatterns(listOf("!before", "tail")).Probe(listOf("Lkotlin/*"))
    val classes = StreamingDexClassScanner.findClasses(
      dex.inputStream(),
      listOf("Lkotlin/*", "Lz/*", "Lmissing/*"),
      strings = probe
    )
    assertEquals(listOf("Lkotlin/*", "Lz/*"), classes)
    assertTrue(probe.stopped)
    assertEquals(setOf("!before"), probe.matches)
  }

  @Test
  fun requiresTwoIndependentRuntimeMarkersForKotlinFallback() {
    val singleMarkerDex = createDex(classWithStringConstants(KOTLIN_RUNTIME_MARKERS.take(1)))
    val twoMarkerDex = createDex(classWithStringConstants(KOTLIN_RUNTIME_MARKERS))

    val singleMarkerMatches = StreamingDexClassScanner.findStringMatches(
      singleMarkerDex.inputStream(),
      KOTLIN_RUNTIME_MARKERS,
      stopAfterMatches = KOTLIN_RUNTIME_MARKERS.size,
      entrySize = singleMarkerDex.size.toLong()
    ).matches
    val twoMarkerMatches = StreamingDexClassScanner.findStringMatches(
      twoMarkerDex.inputStream(),
      KOTLIN_RUNTIME_MARKERS,
      stopAfterMatches = KOTLIN_RUNTIME_MARKERS.size,
      entrySize = twoMarkerDex.size.toLong()
    ).matches

    assertTrue(singleMarkerMatches.size < KOTLIN_RUNTIME_MARKERS.size)
    assertEquals(KOTLIN_RUNTIME_MARKERS.size, twoMarkerMatches.size)
  }

  @Test
  fun stopsWhenMatchedStringsSatisfyAPairBeforeReadingTheLongTail() {
    val markers = listOf("first marker", "second marker")
    val dex = createDex(classWithStringConstants(markers + "z".repeat(2 * MAX_DESCRIPTOR_BYTES)))
    val input = CountingInputStream(dex.inputStream())
    val observedMatches = mutableListOf<List<String>>()

    val result = StreamingDexClassScanner.findStringMatches(
      inputStream = input,
      stringPatterns = markers + "absent marker",
      entrySize = dex.size.toLong(),
      stopWhen = { matches ->
        observedMatches += matches
        matches.containsAll(markers)
      }
    )

    assertEquals(markers, result.matches)
    assertEquals(listOf(markers.take(1), markers), observedMatches)
    assertTrue(input.bytesRead < 64 * 1024, message = "The unrelated long string must not be decoded")
  }

  @Test
  fun keepsTheMatchCountLimitWhenTheCustomStopConditionIsFalse() {
    val markers = listOf("first marker", "second marker")
    val dex = createDex(classWithStringConstants(markers))

    val result = StreamingDexClassScanner.findStringMatches(
      inputStream = dex.inputStream(),
      stringPatterns = markers,
      stopAfterMatches = 1,
      entrySize = dex.size.toLong(),
      stopWhen = { false }
    )

    assertEquals(markers.take(1), result.matches)
  }

  @Test
  fun cancellationStopsStringScanningWithACustomStopCondition() {
    val dex = createDex(classWithStringConstants(listOf("a".repeat(50_000)) + KOTLIN_RUNTIME_MARKERS))
    val input = CountingInputStream(dex.inputStream())

    assertFailsWith<CancellationException> {
      StreamingDexClassScanner.findStringMatches(
        inputStream = input,
        stringPatterns = KOTLIN_RUNTIME_MARKERS,
        entrySize = dex.size.toLong(),
        stopWhen = { false },
        checkCancelled = { if (input.bytesRead >= 8192) throw CancellationException() }
      )
    }
    assertTrue(input.bytesRead < 17_000)
  }

  @Test
  fun findsMarkersAfterAnOversizedNonmatchingString() {
    val dex = createDex(
      classWithStringConstants(
        listOf("a".repeat(MAX_DESCRIPTOR_BYTES + 1)) + KOTLIN_RUNTIME_MARKERS
      )
    )

    val foundStrings = StreamingDexClassScanner.findStringMatches(
      dex.inputStream(),
      KOTLIN_RUNTIME_MARKERS,
      stopAfterMatches = KOTLIN_RUNTIME_MARKERS.size,
      entrySize = dex.size.toLong()
    ).matches

    assertEquals(KOTLIN_RUNTIME_MARKERS, foundStrings)
  }

  @Test
  fun findsNonAsciiExactStringEvidence() {
    val marker = "协程"
    val dex = createDex(classWithStringConstants(listOf(marker)))

    val foundStrings = StreamingDexClassScanner.findStringMatches(
      dex.inputStream(),
      listOf(marker),
      entrySize = dex.size.toLong()
    ).matches

    assertEquals(listOf(marker), foundStrings)
  }

  @Test
  fun findsClassInDexVersion41ContainerHeader() {
    val dex = createDex41("Lcom/example/Container;")
    val headerInput = dex.inputStream()
    assertEquals(1, StreamingDexClassScanner.countClasses(headerInput, dex.size.toLong()))
    assertEquals(dex.size - DEX_CONTAINER_HEADER_SIZE, headerInput.available())

    val found = StreamingDexClassScanner.findClasses(
      dex.inputStream(),
      listOf("Lcom/example/Container;"),
      entrySize = dex.size.toLong()
    )

    assertEquals(listOf("Lcom/example/Container;"), found)
  }

  @Test
  fun shortReadsAndZeroSkipKeepBufferedDescriptorsAndStringsInOrder() {
    val descriptor = "Lsample/" + "x".repeat(8192) + "类;"
    val dex = createDex41(descriptor)
    fun source() = object : ByteArrayInputStream(dex) {
      override fun read(buffer: ByteArray, offset: Int, length: Int) = super.read(buffer, offset, minOf(length, 13))
      var skips = 0
      override fun skip(n: Long) = if (skips++ % 2 == 0) 0L else super.skip(n)
    }
    val probe = StreamingDexClassScanner.StringPatterns(listOf(descriptor)).Probe(emptyList())
    assertEquals(listOf("Lsample/*"), StreamingDexClassScanner.findClasses(source(), listOf("Lsample/*"), strings = probe))
    assertEquals(setOf(descriptor), probe.matches)
    assertEquals(listOf(descriptor), StreamingDexClassScanner.findStringMatches(source(), listOf("missing", descriptor)).matches)
  }

  @Test
  fun stringBudgetIncludesExtendedHeaderAndTerminator() {
    val descriptor = "Lsample/Boundary;"
    val dex = createDex41(descriptor)
    for (budget in listOf(DEX_HEADER_SIZE - 1, DEX_HEADER_SIZE, DEX_CONTAINER_HEADER_SIZE - 1, dex.lastIndex)) {
      val stream = CountingInputStream(dex.inputStream())
      assertFailsWith<StreamingDexClassScanner.ScanLimitExceeded> {
        StreamingDexClassScanner.findStringMatches(stream, listOf(descriptor), maxScanBytes = budget)
      }
      assertTrue(stream.bytesRead <= budget)
    }
    val result = StreamingDexClassScanner.findStringMatches(dex.inputStream(), listOf(descriptor), maxScanBytes = dex.size)
    assertEquals(listOf(descriptor), result.matches)
    assertEquals(dex.size, result.bytesRead)
  }

  @Test
  fun unusedTablesDoNotInvalidateIndependentQueries() {
    val descriptor = "Lsample/Only;"
    val dex = createDex41(descriptor)
    dex.writeIntLe(TYPE_IDS_OFFSET_OFFSET, Int.MAX_VALUE)
    assertEquals(listOf(descriptor), StreamingDexClassScanner.findStringMatches(dex.inputStream(), listOf(descriptor)).matches)
    assertFailsWith<IOException> { StreamingDexClassScanner.countClasses(dex.inputStream(), dex.size.toLong()) }
    val other = createDex41(descriptor)
    other.writeIntLe(STRING_IDS_SIZE_OFFSET, Int.MAX_VALUE)
    assertEquals(1, StreamingDexClassScanner.countClasses(other.inputStream(), other.size.toLong()))
    assertFailsWith<IOException> { StreamingDexClassScanner.findClasses(other.inputStream(), listOf(descriptor)) }
  }

  @Test
  fun headerReadersRejectUnknownVersionsAndInvalidContainerBounds() {
    val valid = createDex41("Lsample/Container;")
    val invalid = listOf(
      valid.copyOf().apply { this[0] = 0 },
      valid.copyOf().apply { this[4] = '1'.code.toByte() },
      valid.copyOf().apply { "03;".toByteArray().copyInto(this, 4) },
      valid.copyOf().apply { this[6] = '2'.code.toByte() },
      valid.copyOf().apply { writeIntLe(ENDIAN_TAG_OFFSET, 0) },
      valid.copyOf().apply { writeIntLe(HEADER_OFFSET_OFFSET, 1) },
      valid.copyOf().apply { writeIntLe(CONTAINER_SIZE_OFFSET, size - 1) },
      valid.copyOf().apply { writeIntLe(CONTAINER_SIZE_OFFSET, size + 1) }
    )
    for (dex in invalid) {
      val size = dex.size.toLong()
      assertFailsWith<IOException> { StreamingDexClassScanner.countClasses(dex.inputStream(), size) }
      assertFailsWith<IOException> { StreamingDexClassScanner.findClasses(dex.inputStream(), listOf("*"), entrySize = size) }
      assertFailsWith<IOException> { StreamingDexClassScanner.findStringMatches(dex.inputStream(), listOf("missing"), entrySize = size).matches }
    }
  }

  @Test
  fun rejectsHeaderSizeBeyondArchiveEntryBeforeReadingTables() {
    val dex = createTruncatedDex()
    val input = CountingInputStream(ByteArrayInputStream(dex))

    assertFailsWith<IOException> {
      StreamingDexClassScanner.findClasses(
        input,
        listOf("Lcom/example/Missing;"),
        entrySize = dex.size.toLong()
      )
    }
    assertEquals(DEX_HEADER_SIZE.toLong(), input.bytesRead)
  }

  @Test
  fun cancellationStopsClassScanBeforeReadingNextBlock() {
    val dex = createDex41("Lcom/example/" + "a".repeat(50_000) + ";")
    var bytesRead = 0
    val input = object : FilterInputStream(dex.inputStream()) {
      override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        return super.read(buffer, offset, length).also { if (it > 0) bytesRead += it }
      }
    }
    assertFailsWith<CancellationException> {
      StreamingDexClassScanner.findClasses(
        input,
        listOf("Lmissing;"),
        entrySize = dex.size.toLong(),
        checkCancelled = { if (bytesRead >= 8192) throw CancellationException() }
      )
    }
    assertTrue(bytesRead < 17_000)
  }

  private fun createDex(vararg classDefs: TestClass) = testDex(classDefs.toList())

  private fun classWithStringConstants(values: List<String>) = TestClass("Lcom/example/Obfuscated;", strings = values)

  private fun createDex41(descriptor: String): ByteArray {
    val descriptorBytes = descriptor.toByteArray()
    val lengthBytes = buildList<Byte> {
      var remaining = descriptor.length
      do {
        val value = remaining and 0x7f
        remaining = remaining ushr 7
        add((value or if (remaining != 0) 0x80 else 0).toByte())
      } while (remaining != 0)
    }.toByteArray()
    val stringIdsOffset = DEX_CONTAINER_HEADER_SIZE
    val typeIdsOffset = stringIdsOffset + UINT_SIZE
    val classDefsOffset = typeIdsOffset + UINT_SIZE
    val descriptorOffset = classDefsOffset + CLASS_DEF_ITEM_SIZE
    val dex = ByteArray(descriptorOffset + lengthBytes.size + descriptorBytes.size + 1)
    "dex\n041\u0000".toByteArray().copyInto(dex)
    dex.writeIntLe(FILE_SIZE_OFFSET, dex.size)
    dex.writeIntLe(HEADER_SIZE_OFFSET, DEX_CONTAINER_HEADER_SIZE)
    dex.writeIntLe(ENDIAN_TAG_OFFSET, ENDIAN_CONSTANT)
    dex.writeIntLe(STRING_IDS_SIZE_OFFSET, 1)
    dex.writeIntLe(STRING_IDS_OFFSET_OFFSET, stringIdsOffset)
    dex.writeIntLe(TYPE_IDS_SIZE_OFFSET, 1)
    dex.writeIntLe(TYPE_IDS_OFFSET_OFFSET, typeIdsOffset)
    dex.writeIntLe(CLASS_DEFS_SIZE_OFFSET, 1)
    dex.writeIntLe(CLASS_DEFS_OFFSET_OFFSET, classDefsOffset)
    dex.writeIntLe(CONTAINER_SIZE_OFFSET, dex.size)
    dex.writeIntLe(HEADER_OFFSET_OFFSET, 0)
    dex.writeIntLe(stringIdsOffset, descriptorOffset)
    dex.writeIntLe(typeIdsOffset, 0)
    dex.writeIntLe(classDefsOffset, 0)
    lengthBytes.copyInto(dex, descriptorOffset)
    descriptorBytes.copyInto(dex, descriptorOffset + lengthBytes.size)
    return dex
  }

  private fun createTruncatedDex(): ByteArray {
    val dex = ByteArray(DEX_HEADER_SIZE + UINT_SIZE * 2)
    "dex\n035\u0000".toByteArray().copyInto(dex)
    dex.writeIntLe(FILE_SIZE_OFFSET, dex.size + CLASS_DEF_ITEM_SIZE)
    dex.writeIntLe(HEADER_SIZE_OFFSET, DEX_HEADER_SIZE)
    dex.writeIntLe(ENDIAN_TAG_OFFSET, ENDIAN_CONSTANT)
    dex.writeIntLe(STRING_IDS_SIZE_OFFSET, 1)
    dex.writeIntLe(STRING_IDS_OFFSET_OFFSET, DEX_HEADER_SIZE)
    dex.writeIntLe(TYPE_IDS_SIZE_OFFSET, 1)
    dex.writeIntLe(TYPE_IDS_OFFSET_OFFSET, DEX_HEADER_SIZE + UINT_SIZE)
    dex.writeIntLe(CLASS_DEFS_SIZE_OFFSET, 1)
    dex.writeIntLe(CLASS_DEFS_OFFSET_OFFSET, dex.size)
    return dex
  }

  private fun ByteArray.writeIntLe(offset: Int, value: Int) {
    this[offset] = value.toByte()
    this[offset + 1] = (value ushr 8).toByte()
    this[offset + 2] = (value ushr 16).toByte()
    this[offset + 3] = (value ushr 24).toByte()
  }

  private class CountingInputStream(input: ByteArrayInputStream) : FilterInputStream(input) {
    var bytesRead: Long = 0
      private set

    override fun read(): Int {
      return super.read().also { if (it >= 0) bytesRead++ }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
      return super.read(buffer, offset, length).also { if (it > 0) bytesRead += it }
    }

    override fun skip(byteCount: Long): Long {
      return super.skip(byteCount).also { bytesRead += it }
    }
  }

  private companion object {
    const val DEX_HEADER_SIZE = 0x70
    const val DEX_CONTAINER_HEADER_SIZE = 0x78
    const val FILE_SIZE_OFFSET = 0x20
    const val HEADER_SIZE_OFFSET = 0x24
    const val ENDIAN_TAG_OFFSET = 0x28
    const val STRING_IDS_SIZE_OFFSET = 0x38
    const val STRING_IDS_OFFSET_OFFSET = 0x3c
    const val TYPE_IDS_SIZE_OFFSET = 0x40
    const val TYPE_IDS_OFFSET_OFFSET = 0x44
    const val CLASS_DEFS_SIZE_OFFSET = 0x60
    const val CLASS_DEFS_OFFSET_OFFSET = 0x64
    const val CONTAINER_SIZE_OFFSET = 0x70
    const val HEADER_OFFSET_OFFSET = 0x74
    const val ENDIAN_CONSTANT = 0x12345678
    const val UINT_SIZE = 4
    const val CLASS_DEF_ITEM_SIZE = 32
    const val MAX_DESCRIPTOR_BYTES = 1024 * 1024
    val KOTLIN_RUNTIME_MARKERS = listOf(
      "kotlin.jvm.functions.Function1",
      "kotlin.coroutines.jvm.internal.BaseContinuationImpl"
    )
  }
}
