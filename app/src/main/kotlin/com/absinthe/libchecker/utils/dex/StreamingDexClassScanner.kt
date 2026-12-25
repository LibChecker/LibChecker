package com.absinthe.libchecker.utils.dex

import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Arrays

/**
 * Finds selected class descriptors or exact strings without materializing the complete DEX in the Java heap.
 *
 * DEX identifier tables and class definitions precede their string data. Keeping only those
 * integer tables lets us stream a compressed DEX entry and retain bounded working memory even
 * when an APK contains an unusually large DEX.
 */
internal object StreamingDexClassScanner {

  /** Reads only the header; class definitions do not need to be decoded to count them. */
  fun countClasses(inputStream: InputStream, entrySize: Long, checkCancelled: () -> Unit = {}): Int {
    val header = inputStream.readHeader(checkCancelled)
    val limit = header.checkedLimit(entrySize)
    return header.checkedClassCount(limit)
  }

  fun findClasses(
    inputStream: InputStream,
    classPatterns: List<String>,
    hasAny: Boolean = false,
    entrySize: Long? = null,
    strings: StringPatterns.Probe? = null,
    checkCancelled: () -> Unit = {}
  ): List<String> {
    if (classPatterns.isEmpty()) return emptyList()

    val patterns = classPatterns.distinct()
    val found = BooleanArray(patterns.size)
    val header = inputStream.readHeader(checkCancelled)
    val dataLimit = header.checkedLimit(entrySize ?: Long.MAX_VALUE)
    val stringIdsSize = header.readIntLe(STRING_IDS_SIZE_OFFSET)
    val typeIdsSize = header.readIntLe(TYPE_IDS_SIZE_OFFSET)
    val classDefsSize = header.readIntLe(CLASS_DEFS_SIZE_OFFSET)
    if (classDefsSize == 0) {
      // A DEX without class definitions can still contain runtime strings.
      if (stringIdsSize != 0) strings?.complete = false
      return emptyList()
    }

    val stringOffset = header.checkedStringOffset(stringIdsSize, dataLimit)
    val typeOffset = header.readIntLe(TYPE_IDS_OFFSET_OFFSET)
    val classOffset = header.readIntLe(CLASS_DEFS_OFFSET_OFFSET)
    header.checkedClassCount(dataLimit)
    if (stringOffset > typeOffset || typeOffset > classOffset) {
      throw IOException("DEX identifier tables are invalid")
    }
    val allocationBytes = (
      stringIdsSize.toLong() +
        typeIdsSize.toLong() +
        classDefsSize.toLong()
      ) * UINT_SIZE
    if (allocationBytes > MAX_INDEX_BYTES) {
      throw IOException("DEX identifier tables exceed the memory budget")
    }

    val cursor = InputCursor(inputStream, checkCancelled, header.size)
    val stringDataOffsets = cursor.readOffsets(stringOffset, stringIdsSize)
    val typeDescriptorIndexes = cursor.readOffsets(typeOffset, typeIdsSize)

    cursor.skipTo(classOffset)
    val classDescriptorOffsets = IntArray(classDefsSize)
    repeat(classDefsSize) { classIndex ->
      val typeIndex = cursor.readIntLe()
      if (typeIndex !in typeDescriptorIndexes.indices) {
        throw IOException("DEX class type index is out of bounds")
      }
      val descriptorIndex = typeDescriptorIndexes[typeIndex]
      if (descriptorIndex !in stringDataOffsets.indices) {
        throw IOException("DEX class descriptor index is out of bounds")
      }
      classDescriptorOffsets[classIndex] = stringDataOffsets[descriptorIndex]
      cursor.skip(CLASS_DEF_ITEM_SIZE - UINT_SIZE)
    }

    checkCancelled()
    Arrays.sort(classDescriptorOffsets)
    checkCancelled()
    // After resolving type IDs the string table can be reordered in place. Every
    // class descriptor points into this table, but a referenced type is not a class.
    if (classDescriptorOffsets.first() < 0) strings?.complete = false
    var probe = strings?.takeIf { it.complete && !it.stopped }
    var offsets = if (probe == null) {
      classDescriptorOffsets
    } else {
      Arrays.sort(stringDataOffsets)
      checkCancelled()
      stringDataOffsets
    }
    val matchers = patterns.map(::ClassPattern)
    val descriptor = DescriptorBuffer()
    var previousOffset = -1
    var nextClass = 0
    var offsetIndex = 0
    while (offsetIndex < offsets.size) {
      val descriptorOffset = offsets[offsetIndex++]
      if (descriptorOffset == previousOffset) continue
      previousOffset = descriptorOffset
      if (probe != null && (nextClass == classDescriptorOffsets.size || descriptorOffset != classDescriptorOffsets[nextClass])) {
        if (!probe.complete) continue
        if (descriptorOffset < cursor.position || descriptorOffset >= dataLimit) {
          probe.complete = false
          continue
        }
        // Never consume a class descriptor while inspecting malformed string data.
        val limit = if (nextClass == classDescriptorOffsets.size) dataLimit else classDescriptorOffsets[nextClass]
        cursor.setReadLimit(minOf(limit, dataLimit))
        try {
          if (descriptorOffset != cursor.position) cursor.skipTo(descriptorOffset)
          cursor.readUleb128()
          cursor.readDescriptor(descriptor)
          probe.accept(descriptor.bytes, descriptor.start, descriptor.size)
        } catch (_: IOException) {
          probe.complete = false
        } finally {
          cursor.setReadLimit(Int.MAX_VALUE)
        }
        continue
      }
      if (descriptorOffset < cursor.position || descriptorOffset >= dataLimit) {
        throw IOException("DEX class descriptor offset is invalid")
      }
      if (descriptorOffset != cursor.position) cursor.skipTo(descriptorOffset)
      cursor.readUleb128()
      cursor.readDescriptor(descriptor)
      if (probe != null) {
        if (cursor.position > dataLimit) probe.complete = false
        probe.accept(descriptor.bytes, descriptor.start, descriptor.size)
        do {
          nextClass++
        } while (nextClass < classDescriptorOffsets.size && classDescriptorOffsets[nextClass] == descriptorOffset)
      }

      for (index in matchers.indices) {
        if (!found[index] && matchers[index].matches(descriptor)) {
          found[index] = true
          if (probe != null && probe.stopAt(patterns[index])) {
            // Class evidence supersedes the fallback. Continue remaining class
            // queries from the next descriptor, even across later DEX entries.
            probe = null
            offsets = classDescriptorOffsets
            offsetIndex = nextClass
          }
        }
      }
      if ((hasAny && found.any { it }) || found.all { it }) {
        break
      }
    }

    return patterns.filterIndexed { index, _ -> found[index] }
  }

  /** Compile once, then use a separate probe for each archive. */
  class StringPatterns(patterns: List<String>) {
    private val buckets = patterns.map { it to it.toByteArray(StandardCharsets.UTF_8) }.groupBy { it.second.first() }

    inner class Probe(private val stopOnClass: List<String>) {
      var stopped = false
        private set

      fun stopAt(pattern: String): Boolean {
        if (pattern in stopOnClass) stopped = true
        return stopped
      }

      val matches = mutableSetOf<String>()
      var complete = true

      fun accept(bytes: ByteArray, offset: Int, size: Int) {
        if (size == 0) return
        val bucket = buckets[bytes[offset]] ?: return
        for (index in bucket.indices) {
          val (pattern, expected) = bucket[index]
          if (size == expected.size && expected.indices.all { bytes[offset + it] == expected[it] }) {
            matches.add(pattern)
            return
          }
        }
      }
    }
  }

  /** Finds exact string constants while retaining only the DEX string offset table in memory. */
  fun findStrings(
    inputStream: InputStream,
    stringPatterns: List<String>,
    stopAfterMatches: Int = stringPatterns.size,
    entrySize: Long? = null,
    checkCancelled: () -> Unit = {}
  ): List<String> = findStringMatches(
    inputStream = inputStream,
    stringPatterns = stringPatterns,
    stopAfterMatches = stopAfterMatches,
    entrySize = entrySize,
    checkCancelled = checkCancelled
  ).matches

  fun findStringMatches(
    inputStream: InputStream,
    stringPatterns: List<String>,
    stopAfterMatches: Int = stringPatterns.size,
    entrySize: Long? = null,
    maxScanBytes: Int = Int.MAX_VALUE,
    stopWhen: ((List<String>) -> Boolean)? = null,
    checkCancelled: () -> Unit = {}
  ): StringMatchResult {
    if (stringPatterns.isEmpty()) return StringMatchResult(emptyList(), 0)

    val patterns = stringPatterns.distinct()
    val requiredMatches = stopAfterMatches.coerceIn(1, patterns.size)
    val found = BooleanArray(patterns.size)
    val header = inputStream.readHeader(checkCancelled, maxScanBytes)
    val dataLimit = header.checkedLimit(entrySize ?: Long.MAX_VALUE)
    val stringCount = header.readIntLe(STRING_IDS_SIZE_OFFSET)
    if (stringCount == 0) return StringMatchResult(emptyList(), header.size)

    val stringOffset = header.checkedStringOffset(stringCount, dataLimit)
    if (stringCount.toLong() * UINT_SIZE > MAX_INDEX_BYTES) throw IOException("DEX string identifiers exceed the memory budget")
    val cursor = InputCursor(inputStream, checkCancelled, header.size, maxScanBytes)
    cursor.setReadLimit(dataLimit)
    val stringDataOffsets = cursor.readOffsets(stringOffset, stringCount)
    checkCancelled()
    Arrays.sort(stringDataOffsets)
    checkCancelled()
    val patternBytes = patterns.map { it.toByteArray(StandardCharsets.UTF_8) }
    val candidates = BooleanArray(patterns.size)
    var matchCount = 0
    var previousOffset = -1
    for (stringOffset in stringDataOffsets) {
      if (stringOffset == previousOffset) continue
      previousOffset = stringOffset
      if (stringOffset < cursor.position || stringOffset >= dataLimit) {
        throw IOException("DEX string data offset is invalid")
      }
      cursor.skipTo(stringOffset)
      cursor.readUleb128()
      val newMatches = cursor.matchExactStrings(patternBytes, found, candidates)
      matchCount += newMatches
      // Evaluate grouped evidence only when a requested string is found, not for
      // every DEX string. The caller can also combine evidence from earlier DEX files.
      if (newMatches > 0 && stopWhen?.invoke(patterns.filterIndexed { index, _ -> found[index] }) == true) break
      if (matchCount >= requiredMatches) break
    }

    return StringMatchResult(patterns.filterIndexed { index, _ -> found[index] }, cursor.consumedBytes)
  }

  // Read the 041 extension only for containers. Header-only scans never need a cursor or index buffers.
  private fun InputStream.readHeader(checkCancelled: () -> Unit, budget: Int = Int.MAX_VALUE): ByteArray {
    checkCancelled()
    if (budget < DEX_HEADER_SIZE) throw ScanLimitExceeded("DEX scan exceeds its read budget")
    val base = ByteArray(DEX_HEADER_SIZE)
    readDexFully(base, checkCancelled)
    if (base.readIntLe(0) != DEX_MAGIC || base[4] != '0'.code.toByte() || base[7] != 0.toByte()) {
      throw IOException("Input is not a DEX file")
    }
    val tens = base[5].toInt() - '0'.code
    val units = base[6].toInt() - '0'.code
    val version = tens * 10 + units
    if (units !in 0..9 || (version != 35 && version !in 37..DEX_CONTAINER_VERSION)) throw IOException("Input is not a supported DEX file")
    if (version != DEX_CONTAINER_VERSION) return base
    if (budget < MAX_HEADER_SIZE) throw ScanLimitExceeded("DEX scan exceeds its read budget")
    return base.copyOf(MAX_HEADER_SIZE).also { readDexFully(it, checkCancelled, DEX_HEADER_SIZE) }
  }

  private fun ByteArray.checkedLimit(entrySize: Long): Int {
    if (readIntLe(HEADER_SIZE_OFFSET) != size) throw IOException("Unsupported DEX header size")
    if (readIntLe(ENDIAN_TAG_OFFSET) != ENDIAN_CONSTANT) throw IOException("Unsupported DEX byte order")
    val fileSize = readIntLe(FILE_SIZE_OFFSET)
    if (fileSize < size) throw IOException("DEX file size is invalid")
    val limit = if (size == MAX_HEADER_SIZE) {
      val containerSize = readIntLe(CONTAINER_SIZE_OFFSET)
      if (readIntLe(HEADER_OFFSET_OFFSET) != 0 || fileSize > containerSize) throw IOException("DEX container bounds are invalid")
      containerSize
    } else {
      fileSize
    }
    if (limit > entrySize) throw IOException("DEX size exceeds its archive entry")
    return limit
  }

  // Validate only the tables a query uses. A header-only count must not inspect string data.
  private fun ByteArray.checkedClassCount(limit: Int): Int {
    val types = readIntLe(TYPE_IDS_SIZE_OFFSET)
    val count = readIntLe(CLASS_DEFS_SIZE_OFFSET)
    if (types > MAX_TYPE_IDS || count > types ||
      !validDexTable(types, readIntLe(TYPE_IDS_OFFSET_OFFSET), UINT_SIZE, size, limit.toLong()) ||
      !validDexTable(count, readIntLe(CLASS_DEFS_OFFSET_OFFSET), CLASS_DEF_ITEM_SIZE, size, limit.toLong())
    ) {
      throw IOException("DEX class table bounds are invalid")
    }
    return count
  }

  private fun ByteArray.checkedStringOffset(count: Int, limit: Int): Int {
    val offset = readIntLe(STRING_IDS_OFFSET_OFFSET)
    if (count > MAX_STRING_IDS || !validDexTable(count, offset, UINT_SIZE, size, limit.toLong())) throw IOException("DEX string table bounds are invalid")
    return offset
  }

  private fun ByteArray.readIntLe(offset: Int): Int {
    return (this[offset].toInt() and 0xff) or
      ((this[offset + 1].toInt() and 0xff) shl 8) or
      ((this[offset + 2].toInt() and 0xff) shl 16) or
      ((this[offset + 3].toInt() and 0xff) shl 24)
  }

  private class ClassPattern(pattern: String) {
    private val prefix = pattern.endsWith('*')
    private val text = pattern.removeSuffix("*")
    private val ascii = text.all { it.code < 128 }

    fun matches(descriptor: DescriptorBuffer): Boolean {
      // Keep the original UTF-8 decoding behavior for Unicode patterns and malformed input.
      if (!ascii) {
        val decoded = String(descriptor.bytes, descriptor.start, descriptor.size, StandardCharsets.UTF_8)
        return if (prefix) decoded.startsWith(text) else decoded == text
      }
      if (descriptor.size < text.length || (!prefix && descriptor.size != text.length)) return false
      for (index in text.indices) {
        if (descriptor.bytes[descriptor.start + index].toInt() != text[index].code) return false
      }
      return true
    }
  }

  // The view is valid only until the next cursor read. Copy only strings spanning buffers.
  private class DescriptorBuffer {
    private var scratch = ByteArray(128)
    var bytes = scratch
      private set
    var start = 0
      private set
    var size = 0
      private set

    fun pointTo(buffer: ByteArray, offset: Int, length: Int) {
      bytes = buffer
      start = offset
      size = length
    }

    fun append(value: Int) {
      if (size == MAX_DESCRIPTOR_BYTES) throw IOException("DEX string is too long")
      if (size == scratch.size) scratch = scratch.copyOf(minOf(scratch.size * 2, MAX_DESCRIPTOR_BYTES))
      scratch[size++] = value.toByte()
      bytes = scratch
    }
  }

  data class StringMatchResult(
    val matches: List<String>,
    val bytesRead: Int
  )

  internal class ScanLimitExceeded(message: String) : IOException(message)

  private class InputCursor(private val inputStream: InputStream, private val checkCancelled: () -> Unit, start: Int, private val budget: Int = Int.MAX_VALUE) {
    var position: Int = start
      private set
    private var readLimit: Int = budget
    private val readBuffer = ByteArray(budget.coerceIn(1, INPUT_BUFFER_SIZE))
    private var readBufferOffset = 0
    private var readBufferSize = 0
    val consumedBytes get() = position + readBufferSize - readBufferOffset

    fun setReadLimit(limit: Int) {
      if (limit < position) throw IOException("DEX data is smaller than its header")
      readLimit = minOf(limit, budget)
    }

    fun readOffsets(offset: Int, count: Int): IntArray {
      skipTo(offset)
      return IntArray(count) { readIntLe() }
    }

    fun readIntLe(): Int {
      if (readBufferSize - readBufferOffset >= UINT_SIZE) {
        requireWithinReadLimit(UINT_SIZE)
        val result = readBuffer.readIntLe(readBufferOffset)
        position += UINT_SIZE
        readBufferOffset += UINT_SIZE
        return result
      }
      val b0 = readByte()
      val b1 = readByte()
      val b2 = readByte()
      val b3 = readByte()
      return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    fun readUleb128(): Int {
      var result = 0
      for (index in 0 until MAX_ULEB128_BYTES) {
        val current = readByte()
        result = result or ((current and 0x7f) shl (index * 7))
        if ((current and 0x80) == 0) return result
      }
      throw IOException("Invalid DEX ULEB128 value")
    }

    // A failed fast path leaves the cursor unchanged for the streaming fallback.
    private fun consumeBufferedString(): Int {
      val start = readBufferOffset
      var end = start
      while (end < readBufferSize && readBuffer[end].toInt() != 0) end++
      if (end == readBufferSize) return -1
      val length = end - start
      requireWithinReadLimit(length + 1)
      position += length + 1
      readBufferOffset = end + 1
      return length
    }

    fun readDescriptor(output: DescriptorBuffer) {
      val start = readBufferOffset
      val length = consumeBufferedString()
      if (length >= 0) return output.pointTo(readBuffer, start, length)
      output.pointTo(readBuffer, 0, 0)
      while (true) {
        val current = readByte()
        if (current == 0) return
        output.append(current)
      }
    }

    fun skipTo(targetPosition: Int) {
      if (targetPosition < position) {
        throw IOException("DEX offsets are not streamable")
      }
      skip(targetPosition - position)
    }

    fun skip(count: Int) {
      checkCancelled()
      requireWithinReadLimit(count)
      var remaining = count
      while (remaining > 0) {
        val buffered = minOf(readBufferSize - readBufferOffset, remaining)
        if (buffered > 0) {
          readBufferOffset += buffered
          remaining -= buffered
          position += buffered
          continue
        }
        checkCancelled()
        val skipped = inputStream.skip(minOf(remaining, INPUT_BUFFER_SIZE).toLong()).coerceAtMost(remaining.toLong()).toInt()
        if (skipped > 0) {
          remaining -= skipped
          position += skipped
        } else {
          readByte()
          remaining--
        }
      }
    }

    private fun readByte(): Int {
      requireWithinReadLimit(1)
      if (readBufferOffset == readBufferSize) {
        do {
          checkCancelled()
          val count = inputStream.read(readBuffer, 0, minOf(readBuffer.size, readLimit - position))
          if (count < 0) throw IOException("Unexpected end of DEX")
          readBufferSize = count
        } while (readBufferSize == 0)
        readBufferOffset = 0
      }
      val value = readBuffer[readBufferOffset++].toInt() and 0xff
      position++
      return value
    }

    fun matchExactStrings(
      patterns: List<ByteArray>,
      found: BooleanArray,
      candidates: BooleanArray
    ): Int {
      val start = readBufferOffset
      val length = consumeBufferedString()
      if (length >= 0) {
        var matches = 0
        for (index in patterns.indices) {
          val pattern = patterns[index]
          if (!found[index] && length == pattern.size && pattern.indices.all { readBuffer[start + it] == pattern[it] }) {
            found[index] = true
            matches++
          }
        }
        return matches
      }
      // Unlike class names, arbitrary constants may be larger than the descriptor budget.
      var activeCandidates = 0
      patterns.indices.forEach { index ->
        candidates[index] = !found[index]
        if (candidates[index]) activeCandidates++
      }
      var stringLength = 0
      while (true) {
        val current = readByte()
        if (current == 0) break
        if (activeCandidates > 0) {
          patterns.indices.forEach { index ->
            if (
              candidates[index] &&
              (stringLength >= patterns[index].size || current != (patterns[index][stringLength].toInt() and 0xff))
            ) {
              candidates[index] = false
              activeCandidates--
            }
          }
        }
        stringLength++
      }

      var newMatches = 0
      patterns.indices.forEach { index ->
        if (candidates[index] && stringLength == patterns[index].size) {
          found[index] = true
          newMatches++
        }
      }
      return newMatches
    }

    private fun requireWithinReadLimit(count: Int) {
      if (count < 0 || position.toLong() + count > readLimit) {
        if (count >= 0 && readLimit == budget && budget != Int.MAX_VALUE) throw ScanLimitExceeded("DEX scan exceeds its read budget")
        throw IOException("DEX read exceeds its data bounds")
      }
    }
  }

  private const val DEX_HEADER_SIZE = 0x70
  internal const val MAX_HEADER_SIZE = 0x78
  private const val DEX_CONTAINER_VERSION = 41
  private const val FILE_SIZE_OFFSET = 0x20
  private const val HEADER_SIZE_OFFSET = 0x24
  private const val ENDIAN_TAG_OFFSET = 0x28
  private const val STRING_IDS_SIZE_OFFSET = 0x38
  private const val STRING_IDS_OFFSET_OFFSET = 0x3c
  private const val TYPE_IDS_SIZE_OFFSET = 0x40
  private const val TYPE_IDS_OFFSET_OFFSET = 0x44
  private const val CLASS_DEFS_SIZE_OFFSET = 0x60
  private const val CLASS_DEFS_OFFSET_OFFSET = 0x64
  private const val CONTAINER_SIZE_OFFSET = 0x70
  private const val HEADER_OFFSET_OFFSET = 0x74
  private const val ENDIAN_CONSTANT = 0x12345678
  private const val UINT_SIZE = 4
  private const val CLASS_DEF_ITEM_SIZE = 32
  private const val MAX_STRING_IDS = 8_000_000
  private const val MAX_TYPE_IDS = 65_535
  private const val MAX_INDEX_BYTES = 36L * 1024 * 1024
  private const val MAX_ULEB128_BYTES = 5
  private const val MAX_DESCRIPTOR_BYTES = 1024 * 1024
  private const val INPUT_BUFFER_SIZE = 8 * 1024
  private const val DEX_MAGIC = 0x0a786564 // "dex\n" in little-endian order
}

// Empty tables have no offset. Use Long arithmetic before testing untrusted table extents.
internal fun validDexTable(count: Int, offset: Int, width: Int, headerSize: Int, limit: Long): Boolean {
  if (count == 0) return offset == 0
  return count > 0 && offset >= headerSize && offset % 4 == 0 && offset + count.toLong() * width <= limit
}
