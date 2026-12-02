package com.absinthe.libchecker.utils.apk.font

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BundledFontMetadataTest {
  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun readsInternalNameAndOnlyCoveredSampleCharacters() {
    val cmap = unicodeGroups(0x30..0x31, 0x41..0x41, 0x61..0x61, 0x5c71..0x5c71)
    val file = temporaryFolder.newFile("RV.ttf").apply { writeBytes(font("Test Medium", cmap)) }
    assertEquals(FontFaceMetadata("Test Medium", "山 Aa 01"), BundledFontMetadata.read(file, 0))
    assertNull(BundledFontMetadata.read(file, 1))
  }

  @Test
  fun indexesCollectionMembersUsingAbsoluteTableOffsetsOnTheSameHandle() {
    val firstOffset = 20
    val first = font("Icons", iconSegment(), firstOffset, mapOf("OS/2" to os2(525, family = 12)))
    val secondOffset = firstOffset + first.size
    val second = font(
      "Supplementary",
      unicodeGroups(0x100001..0x100002),
      secondOffset,
      mapOf("OS/2" to os2(400, panoseStyle = 11), "fvar" to axis("wght", 125.25f, 401.5f, 920.75f))
    )
    val collection = ByteBuffer.allocate(secondOffset + second.size)
      .putInt(0x74746366).putInt(0x00020000).putInt(2)
      .putInt(firstOffset).putInt(secondOffset).put(first).put(second).array()

    assertEquals(2, BundledFontMetadata.faceCount(collection.copyOf(12)))
    val file = temporaryFolder.newFile("typefaces.otc").apply { writeBytes(collection) }
    RandomAccessFile(file, "r").use { input ->
      val sample = String(intArrayOf(0x100001, 0x100002), 0, 2)
      assertEquals(
        FontFaceMetadata("Supplementary", sample, 401.5f, 125.25f..920.75f, FontCategory.SANS_SERIF, isVariable = true, isIconSample = true),
        BundledFontMetadata.read(input, 1)
      )
      // Zero entries in the glyph array stay missing even when the segment has a nonzero delta.
      assertEquals(
        FontFaceMetadata("Icons", "\ue001\ue002\ue004", 525f, category = FontCategory.SYMBOL, isIconSample = true),
        BundledFontMetadata.read(input, 0)
      )
      assertNull(BundledFontMetadata.read(input, 2))
    }
  }

  @Test
  fun rejectsTruncatedOrOversizedHeadersAndOffsets() {
    val collection = ByteBuffer.allocate(12).putInt(0x74746366).putInt(0x00010000).putInt(-1)
    assertEquals(0, BundledFontMetadata.faceCount(collection.array()))
    assertEquals(0, BundledFontMetadata.faceCount("OTTO".toByteArray()))
    val data = font("Damaged", unicodeGroups(0x41..0x42))
    val fields = ByteBuffer.wrap(data)
    fields.putInt(36, -4) // Unsigned offset outside the file in the cmap record.
    val file = temporaryFolder.newFile("font.otf").apply { writeBytes(data) }
    assertEquals(FontFaceMetadata("Damaged", null), BundledFontMetadata.read(file, 0))
    file.writeBytes(data.copyOf(43)) // Truncated directory.
    assertNull(BundledFontMetadata.read(file, 0))
  }

  @Test
  fun invalidNameDoesNotHideValidGlyphs() {
    val data = font("Broken", iconSegment())
    val nameOffset = ByteBuffer.wrap(data).getInt(20)
    ByteBuffer.wrap(data).putShort(nameOffset + 16, 0x7fff)
    val file = temporaryFolder.newFile("font.ttf").apply { writeBytes(data) }
    assertEquals(FontFaceMetadata(null, "\ue001\ue002\ue004", isIconSample = true), BundledFontMetadata.read(file, 0))
  }

  @Test
  fun symbolFontWithLatinMappingsStillShowsRepresentativeSymbols() {
    val cmap = unicodeGroups(0x30..0x39, 0x41..0x5a, 0x61..0x7a, 0xe301..0xe3ff)
    val file = temporaryFolder.newFile("icons.ttf").apply { writeBytes(font("Symbols", cmap)) }
    assertEquals(
      FontFaceMetadata("Symbols", String((0xe301..0xe308).toList().toIntArray(), 0, 8), isIconSample = true),
      BundledFontMetadata.read(file, 0)
    )
  }

  @Test
  fun numberFacesPreviewDigitsInsteadOfTheirMinusSign() {
    assertEquals("0123", sample(0x2b..0x2e, 0x30..0x39, 0xa5..0xa5, 0x2212..0x2212).sample)
    assertEquals("بت", sample(0x30..0x39, 0x628..0x628, 0x62a..0x62a).sample)
  }

  @Test
  fun standaloneBmpIconsAreSpacedEvenWithDigitMappings() {
    val icons = sample(0x30..0x39, 0x231a..0x231b, 0x23e9..0x23ec, 0x23f0..0x23f0, 0x23f3..0x23f3)
    assertEquals(FontFaceMetadata("Face", "⌚⌛⏩⏪⏫⏬⏰⏳", isIconSample = true), icons)
  }

  @Test
  fun placeholderCharactersDoNotMakeAnOtherwiseEmptyPreview() {
    assertNull(sample(0..0x1f, 0xfffc..0xfffd).sample)
    assertEquals("★", sample(0x2605..0x2605, 0xfffc..0xfffd).sample)
  }

  @Test
  fun joiningTextFlagsAndEmojiModifiersKeepNaturalSpacingEvenInASymbolFont() {
    for (sample in listOf("بت", "🇨🇳", "🏊🏻")) {
      val ranges = sample.codePoints().toArray().map { it..it }.toTypedArray()
      val file = temporaryFolder.newFile().apply {
        writeBytes(font("Face", unicodeGroups(*ranges), extraTables = mapOf("OS/2" to os2(400, family = 12))))
      }
      assertEquals(FontFaceMetadata("Face", sample, 400f, category = FontCategory.SYMBOL), BundledFontMetadata.read(file, 0))
    }
  }

  @Test
  fun usesExplicitFamilyAndSpacingFieldsForClassification() {
    val fixed = ByteBuffer.allocate(32).putInt(0, 0x00030000).putInt(12, 1).array()
    assertEquals(FontCategory.MONOSPACE, readWithTables("post" to fixed).category)
    assertEquals(FontCategory.MONOSPACE, readWithTables("OS/2" to os2(400, family = 8, proportion = 9)).category)
    assertEquals(FontCategory.SYMBOL, readWithTables("post" to fixed, "OS/2" to os2(400, panoseFamily = 5)).category)
    assertEquals(FontCategory.SERIF, readWithTables("OS/2" to os2(400, family = 7)).category)
    assertEquals(FontCategory.SERIF, readWithTables("OS/2" to os2(400, panoseStyle = 2)).category)
    assertEquals(FontCategory.SCRIPT, readWithTables("OS/2" to os2(400, panoseFamily = 3)).category)
    assertEquals(FontCategory.DECORATIVE, readWithTables("OS/2" to os2(400, family = 9)).category)
    assertNull(readWithTables("OS/2" to os2(400, family = 6)).category)
  }

  @Test
  fun widthOnlyVariableFontKeepsItsStaticWeight() {
    val metadata = readWithTables("OS/2" to os2(550), "fvar" to axis("wdth", 75f, 100f, 120f))
    assertEquals(FontFaceMetadata("Face", "A", weight = 550f, isVariable = true), metadata)
  }

  @Test
  fun malformedMetricsDoNotDiscardTheNameOrReportInventedValues() {
    val truncatedInstances = axis("wght", 1f, 400f, 1000f).also { ByteBuffer.wrap(it).putShort(12, 3) }
    val invalidAxes = listOf(
      truncatedInstances,
      axis("wght", 300f, 100f, 900f),
      axis("wght", 0f, 400f, 1001f),
      axis("wght", 1f, 400f, 1000f).copyOf(34)
    )
    for (invalid in invalidAxes) {
      val metadata = readWithTables("OS/2" to os2(625), "fvar" to invalid)
      assertEquals(FontFaceMetadata("Face", "A", weight = 625f), metadata)
    }
    assertEquals(FontFaceMetadata("Face", "A"), readWithTables("OS/2" to os2(1001), "post" to ByteArray(13)))
    assertEquals(FontFaceMetadata("Face", "A"), readWithTables("OS/2" to os2(0)))
  }

  private fun readWithTables(vararg tables: Pair<String, ByteArray>): FontFaceMetadata {
    val file = temporaryFolder.newFile().apply { writeBytes(font("Face", unicodeGroups(0x41..0x41), extraTables = mapOf(*tables))) }
    return requireNotNull(BundledFontMetadata.read(file, 0))
  }

  private fun sample(vararg ranges: IntRange): FontFaceMetadata {
    val file = temporaryFolder.newFile().apply { writeBytes(font("Face", unicodeGroups(*ranges))) }
    return requireNotNull(BundledFontMetadata.read(file, 0))
  }

  private fun os2(weight: Int, family: Int = 0, panoseFamily: Int = 2, panoseStyle: Int = 0, proportion: Int = 0): ByteArray = ByteBuffer.allocate(96).apply {
    putShort(0, 4).putShort(4, weight.toShort())
    put(30, family.toByte()).put(32, panoseFamily.toByte()).put(33, panoseStyle.toByte()).put(35, proportion.toByte())
  }.array()

  private fun axis(tag: String, min: Float, default: Float, max: Float): ByteArray = ByteBuffer.allocate(36).apply {
    putInt(0x00010000).putShort(16).putShort(2).putShort(1).putShort(20).putShort(0).putShort(8)
    put(tag.toByteArray()).putInt((min * 65536).toInt()).putInt((default * 65536).toInt()).putInt((max * 65536).toInt())
    putShort(0).putShort(256)
  }.array()

  private fun font(name: String, subtable: ByteArray, absoluteStart: Int = 0, extraTables: Map<String, ByteArray> = emptyMap()): ByteArray {
    val encoded = name.toByteArray(Charsets.UTF_16BE)
    val names = ByteBuffer.allocate(18 + encoded.size).apply {
      putShort(0).putShort(1).putShort(18)
      putShort(3).putShort(1).putShort(0x0409).putShort(4)
      putShort(encoded.size.toShort()).putShort(0).put(encoded)
    }.array()
    val cmap = ByteBuffer.allocate(12 + subtable.size).apply {
      putShort(0).putShort(1).putShort(3).putShort(10).putInt(12).put(subtable)
    }.array()
    val tables = mapOf("name" to names, "cmap" to cmap) + extraTables
    val tableStart = 12 + 16 * tables.size
    return ByteBuffer.allocate(tableStart + tables.values.sumOf { it.size }).apply {
      putInt(0x4f54544f).putShort(tables.size.toShort()).position(12)
      var nextTable = absoluteStart + tableStart
      for ((tag, contents) in tables) {
        put(tag.toByteArray()).putInt(0).putInt(nextTable).putInt(contents.size)
        nextTable += contents.size
      }
      tables.values.forEach { put(it) }
    }.array()
  }

  private fun unicodeGroups(vararg ranges: IntRange): ByteArray {
    val table = ByteBuffer.allocate(16 + 12 * ranges.size)
    table.putShort(12).putShort(0).putInt(table.capacity()).putInt(0).putInt(ranges.size)
    for (range in ranges) table.putInt(range.first).putInt(range.last).putInt(1)
    return table.array()
  }

  private fun iconSegment(): ByteArray = ByteBuffer.allocate(42).apply {
    putShort(4).putShort(42).putShort(0).putShort(4).putShort(4).putShort(1).putShort(0)
    putShort(0xe004.toShort()).putShort(-1).putShort(0) // Segment ends and padding.
    putShort(0xe000.toShort()).putShort(-1) // Segment starts.
    putShort(1).putShort(1) // Glyph ID deltas.
    putShort(4).putShort(0) // Offsets relative to each offset word.
    putShort(0).putShort(1).putShort(2).putShort(0).putShort(3)
  }.array()
}
