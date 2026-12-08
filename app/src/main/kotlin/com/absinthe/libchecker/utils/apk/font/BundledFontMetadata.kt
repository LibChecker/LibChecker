package com.absinthe.libchecker.utils.apk.font

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer

enum class FontCategory { SERIF, SANS_SERIF, MONOSPACE, SCRIPT, DECORATIVE, SYMBOL }

data class FontFaceMetadata(
  val name: String?,
  val sample: String?,
  val weight: Float? = null,
  val weightRange: ClosedFloatingPointRange<Float>? = null,
  val category: FontCategory? = null,
  val isVariable: Boolean = false,
  val isIconSample: Boolean = false
)

object BundledFontMetadata {
  private const val TRUE_TYPE = 0x00010000
  private const val OPEN_TYPE = 0x4f54544f // OTTO
  private const val COLLECTION = 0x74746366 // ttcf
  private const val NAME = 0x6e616d65
  private const val CMAP = 0x636d6170
  private const val OS2 = 0x4f532f32
  private const val POST = 0x706f7374
  private const val FVAR = 0x66766172
  private const val WEIGHT_AXIS = 0x77676874 // wght
  private const val HEADER_SIZE = 12

  fun faceCount(header: ByteArray): Int {
    if (header.size < HEADER_SIZE) return 0
    val fields = ByteBuffer.wrap(header)
    return when (fields.getInt(0)) {
      TRUE_TYPE, OPEN_TYPE -> if (fields.u16(4) in 1..4095) 1 else 0

      COLLECTION -> when (fields.getInt(4)) {
        0x00010000, 0x00020000 -> fields.getInt(8).takeIf { it in 1..256 } ?: 0
        else -> 0
      }

      else -> 0
    }
  }

  fun read(file: File, faceIndex: Int): FontFaceMetadata? = runCatching {
    RandomAccessFile(file, "r").use { input -> read(input, faceIndex) }
  }.getOrElse { failure ->
    if (failure !is IOException) throw failure
    null
  }

  /** Reads from the caller-owned file. Concurrent reads must use independent file handles. */
  fun read(input: RandomAccessFile, faceIndex: Int): FontFaceMetadata? = runCatching {
    input.seek(0)
    readFace(input, faceIndex)
  }.getOrElse { failure ->
    if (failure !is IOException) throw failure
    null
  }

  private fun readFace(input: RandomAccessFile, faceIndex: Int): FontFaceMetadata? {
    val header = ByteArray(HEADER_SIZE)
    input.readFully(header)
    if (faceIndex !in 0 until faceCount(header)) return null
    if (ByteBuffer.wrap(header).getInt(0) == COLLECTION) {
      input.seek(HEADER_SIZE + 4L * faceIndex)
      input.seek(input.readInt().toUInt().toLong())
      input.readFully(header)
    }
    val fields = ByteBuffer.wrap(header)
    if (fields.getInt(0) != TRUE_TYPE && fields.getInt(0) != OPEN_TYPE) return null
    val tableCount = fields.u16(4)
    if (tableCount !in 1..4095) return null
    val directory = ByteBuffer.wrap(ByteArray(16 * tableCount).also(input::readFully))
    fun table(tag: Int, maxBytes: Int, prefixOnly: Boolean = false): ByteBuffer? {
      val index = (0 until tableCount).firstOrNull { directory.getInt(it * 16) == tag } ?: return null
      val record = index * 16
      val position = directory.getInt(record + 8).toUInt().toLong()
      val length = directory.getInt(record + 12)
      if (length <= 0 || length > input.length() - position || (!prefixOnly && length > maxBytes)) return null
      input.seek(position)
      return ByteBuffer.wrap(ByteArray(minOf(length, maxBytes)).also(input::readFully))
    }
    val os2 = table(OS2, 42, prefixOnly = true)?.takeIf { it.limit() == 42 && it.u16(0) in 0..5 }
    val post = table(POST, 32, prefixOnly = true)
    val fixedPitch = post != null && post.limit() == 32 && when (post.getInt(0)) {
      0x00010000, 0x00020000, 0x00025000, 0x00030000 -> post.getInt(12) != 0
      else -> false
    }
    val variations = table(FVAR, 1024 * 1024)?.variations()
    val sample = table(CMAP, 4 * 1024 * 1024)?.glyphSample()?.text()
    return FontFaceMetadata(
      name = table(NAME, 1024 * 1024)?.fullName(),
      sample = sample,
      weight = variations?.weight ?: os2?.u16(4)?.takeIf { it in 1..1000 }?.toFloat(),
      weightRange = variations?.weightRange,
      category = fontCategory(os2, fixedPitch),
      isVariable = variations != null,
      isIconSample = sample != null && sample.codePointCount(0, sample.length) > 1 && sample.codePoints().allMatch(::isIndependentIcon)
    )
  }

  private fun fontCategory(os2: ByteBuffer?, fixedPitch: Boolean): FontCategory? {
    val family = os2?.get(30)?.toInt() // High byte of sFamilyClass is the IBM family.
    val panoseFamily = os2?.get(32)?.toInt()
    return when {
      family == 12 || panoseFamily == 5 -> FontCategory.SYMBOL

      family == 10 || panoseFamily == 3 -> FontCategory.SCRIPT

      family == 9 || panoseFamily == 4 -> FontCategory.DECORATIVE

      fixedPitch || (panoseFamily == 2 && os2.get(35).toInt() == 9) -> FontCategory.MONOSPACE

      family in 1..5 || family == 7 -> FontCategory.SERIF

      family == 8 -> FontCategory.SANS_SERIF

      panoseFamily == 2 -> when (os2.get(33).toInt()) {
        in 2..10 -> FontCategory.SERIF
        in 11..15 -> FontCategory.SANS_SERIF
        else -> null
      }

      else -> null
    }
  }

  private data class Variations(val weight: Float?, val weightRange: ClosedFloatingPointRange<Float>?)

  private fun ByteBuffer.variations(): Variations? {
    if (limit() < 16 || getInt(0) != 0x00010000) return null
    val offset = u16(4)
    val axes = u16(8)
    val axisSize = u16(10)
    val instances = u16(12)
    val instanceSize = u16(14)
    if (offset < 16 || axes == 0 || axisSize != 20) return null
    if (instances > 0 && instanceSize != 4 + 4 * axes && instanceSize != 6 + 4 * axes) return null
    if (offset + axes * axisSize + instances.toLong() * instanceSize > limit()) return null
    var weight: Float? = null
    var weightRange: ClosedFloatingPointRange<Float>? = null
    val seenTags = mutableSetOf<Int>()
    var canVary = false
    for (index in 0 until axes) {
      val record = offset + index * axisSize
      val tag = getInt(record)
      if (!seenTags.add(tag) || (record until record + 4).any { get(it).toInt() !in 32..126 }) return null
      val min = getInt(record + 4)
      val default = getInt(record + 8)
      val max = getInt(record + 12)
      if (default !in min..max) return null
      if (min < max) canVary = true
      if (tag == WEIGHT_AXIS) {
        if (min < 65536 || max > 1000 * 65536) return null
        weight = default / 65536f
        if (min < max) weightRange = (min / 65536f)..(max / 65536f)
      }
    }
    return if (canVary) Variations(weight, weightRange) else null
  }

  private fun ByteBuffer.fullName(): String? {
    if (limit() < 6 || u16(0) > 1) return null
    val count = u16(2)
    val storage = u16(4)
    if (storage !in (6 + 12 * count)..limit()) return null
    var name: String? = null
    var bestRank = 0
    repeat(count) { index ->
      val record = 6 + 12 * index
      if (u16(record + 6) != 4) return@repeat // Full font name, including its style.
      val platform = u16(record)
      val encoding = u16(record + 2)
      val language = u16(record + 4)
      val rank = when {
        platform == 3 && isWindowsUnicodeEncoding(encoding) -> if (language == 0x0409) 4 else 3
        platform == 0 -> 2
        platform == 1 && encoding == 0 -> 1
        else -> return@repeat
      }
      val length = u16(record + 8)
      val offset = storage + u16(record + 10)
      if (rank <= bestRank || length !in 1..1024 || offset + length > limit()) return@repeat
      val charset = if (platform == 1) {
        if ((offset until offset + length).any { get(it) < 0 }) return@repeat
        Charsets.US_ASCII
      } else {
        if (length % 2 != 0) return@repeat
        Charsets.UTF_16BE
      }
      val text = String(array(), arrayOffset() + offset, length, charset).trim()
      if (text.isNotEmpty() && text.none { it.isISOControl() || it.category == CharCategory.FORMAT }) {
        bestRank = rank
        name = text
      }
    }
    return name
  }

  private fun ByteBuffer.glyphSample(): GlyphSample? {
    if (limit() < 4 || u16(0) != 0) return null
    val count = u16(2)
    if (4 + 8 * count > limit()) return null
    var bestRank = 0
    var best: ByteBuffer? = null
    repeat(count) { index ->
      val record = 4 + index * 8
      val platform = u16(record)
      val encoding = u16(record + 2)
      if (platform != 0 && !(platform == 3 && isWindowsUnicodeEncoding(encoding))) return@repeat
      val offset = getInt(record + 4)
      if (offset !in 0..limit() - 8) return@repeat
      val format = u16(offset)
      val rank = (if (platform == 3 && encoding == 0) 0 else 10) + when (format) {
        12 -> 4
        4 -> 3
        13 -> 2
        6 -> 1
        else -> return@repeat
      }
      val length = if (format >= 12) getInt(offset + 4) else u16(offset + 2)
      if (rank > bestRank && length in 8..limit() - offset) {
        best = ByteBuffer.wrap(array(), arrayOffset() + offset, length).slice()
        bestRank = rank
      }
    }
    val table = best ?: return null
    val sample = GlyphSample()
    when (table.u16(0)) {
      4 -> table.visitSegments(sample)

      6 -> {
        if (table.limit() < 10) return null
        val start = table.u16(6)
        val entries = table.u16(8)
        if (10 + 2 * entries > table.limit()) return null
        sample.addRange(start, start + entries - 1) { table.u16(10 + 2 * (it - start)) != 0 }
      }

      else -> table.visitGroups(sample)
    }
    return sample
  }

  private fun ByteBuffer.visitSegments(sample: GlyphSample) {
    if (limit() < 16) return
    val segments = u16(6) / 2
    if (16 + 8 * segments > limit()) return
    var previousEnd = -1
    repeat(segments) { index ->
      val end = u16(14 + 2 * index)
      val start = u16(16 + 2 * segments + 2 * index)
      if (start <= previousEnd || start > end) return
      previousEnd = end
      val delta = u16(16 + 4 * segments + 2 * index)
      val rangeField = 16 + 6 * segments + 2 * index
      val offset = u16(rangeField)
      sample.addRange(start, end) { code ->
        val glyph = if (offset == 0) {
          code
        } else {
          val position = rangeField + offset + 2 * (code - start)
          if (position > limit() - 2) return@addRange false
          u16(position).takeUnless { it == 0 } ?: return@addRange false
        }
        ((glyph + delta) and 0xffff) != 0
      }
    }
  }

  private fun ByteBuffer.visitGroups(sample: GlyphSample) {
    if (limit() < 16) return
    val groups = getInt(12)
    if (groups !in 1..(limit() - 16) / 12) return
    val sequential = u16(0) == 12
    var previousEnd = -1
    repeat(groups) { index ->
      val record = 16 + 12 * index
      val start = getInt(record)
      val end = getInt(record + 4)
      if (start <= previousEnd || end !in start..Character.MAX_CODE_POINT) return
      previousEnd = end
      val glyph = getInt(record + 8).toLong()
      sample.addRange(start, end) { code -> (glyph + if (sequential) code - start else 0) in 1..65535L }
    }
  }

  private class GlyphSample {
    private val preferred = "山川湖海Aa0123"
    private val present = BooleanArray(preferred.length)
    private val other = mutableListOf<Int>()
    private val nonLatin = mutableListOf<Int>()
    private val symbols = mutableListOf<Int>()
    private var totalSpan = 0
    private var symbolSpan = 0
    private val prefersSymbols: Boolean get() = symbols.isNotEmpty() && symbolSpan * 2 > totalSpan

    inline fun addRange(start: Int, end: Int, hasGlyph: (Int) -> Boolean) {
      for (index in preferred.indices) {
        val code = preferred[index].code
        if (code in start..end && hasGlyph(code)) present[index] = true
      }
      totalSpan += end - start + 1
      other.collect(start, end, hasGlyph)
      nonLatin.collect(maxOf(0x0100, start), end, hasGlyph)
      // Icon and emoji fonts sometimes map ASCII for ligature names or keycap sequences.
      for (range in SYMBOL_RANGES) {
        val first = maxOf(start, range.first)
        val last = minOf(end, range.last)
        if (first <= last) {
          symbolSpan += last - first + 1
          symbols.collect(first, last, hasGlyph)
        }
      }
    }

    private inline fun MutableList<Int>.collect(first: Int, last: Int, hasGlyph: (Int) -> Boolean) {
      for (code in first..last) {
        if (size == 8) break
        if (isVisibleCharacter(code) && hasGlyph(code)) add(code)
      }
    }

    fun text(): String? {
      if (prefersSymbols) return symbols.toGlyphs()
      val fallback = nonLatin.ifEmpty { other }
      if (present.take(6).any { it } || fallback.all(::isNumericNotation)) {
        val parts = listOf(0..3, 4..5, 6..9).map { group -> group.filter { present[it] }.joinToString("") { preferred[it].toString() } }
        parts.filter(String::isNotEmpty).joinToString(" ").takeIf(String::isNotEmpty)?.let { return it }
      }
      return fallback.toGlyphs().ifEmpty { null }
    }

    private fun isNumericNotation(code: Int): Boolean = when (Character.getType(code)) {
      Character.CURRENCY_SYMBOL.toInt(), in Character.DASH_PUNCTUATION.toInt()..Character.OTHER_PUNCTUATION.toInt() -> true
      else -> code in '0'.code..'9'.code || code == '+'.code || code == 0x2212
    }

    private fun List<Int>.toGlyphs(): String = buildString { this@toGlyphs.forEach { appendCodePoint(it) } }

    private fun isVisibleCharacter(code: Int): Boolean = when (Character.getType(code)) {
      Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.SURROGATE.toInt(), Character.UNASSIGNED.toInt(),
      Character.SPACE_SEPARATOR.toInt(), Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt(),
      Character.NON_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt() -> false

      else -> code != 0xfffc && code != 0xfffd
    }

    private companion object {
      val SYMBOL_RANGES = listOf(0xe000..0xf8ff, 0x1f000..0x1faff, 0xf0000..0xffffd, 0x100000..0x10fffd)
    }
  }

  private fun isIndependentIcon(code: Int): Boolean {
    // Regional indicators and skin tones can combine with adjacent emoji.
    if (code in 0x1f1e6..0x1f1ff || code in 0x1f3fb..0x1f3ff) return false
    return when (Character.getType(code)) {
      Character.PRIVATE_USE.toInt(), Character.OTHER_SYMBOL.toInt() -> true
      else -> code in 0x2190..0x21ff || code in 0x1f000..0x1faff
    }
  }

  private fun ByteBuffer.u16(offset: Int): Int = getShort(offset).toInt() and 0xffff

  private fun isWindowsUnicodeEncoding(encoding: Int): Boolean = encoding == 0 || encoding == 1 || encoding == 10
}
