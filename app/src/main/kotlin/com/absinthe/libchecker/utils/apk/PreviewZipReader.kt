package com.absinthe.libchecker.utils.apk

import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.STRING_ABI_MAP
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlinx.coroutines.CancellationException
import timber.log.Timber

internal data class PreviewArchive(
  val manifest: ByteArray,
  val nativeLibs: Map<Int, List<Pair<String, Int>>>
)

internal class InvalidPreviewDirectory(cause: Exception) : Exception(cause)

internal class PreviewZipReader(private val checkCancelled: () -> Unit) {
  fun read(
    archiveLength: Long,
    tail: ByteArray,
    readRange: (Long, Long) -> ByteArray
  ): PreviewArchive {
    val eocd = runCatching {
      resolveDirectoryInfo(tail, archiveLength - tail.size) { offset ->
        readRange(offset, ZIP64_EOCD_MIN_SIZE.toLong())
      }
    }.getOrElse { error ->
      if (error is CancellationException) throw error
      if (error !is Exception) throw error
      throw InvalidPreviewDirectory(error)
    }
    validateDirectory(eocd, archiveLength)
    val entries = parseCentralDirectory(readRange(eocd.centralDirectoryOffset, eocd.centralDirectorySize))
    val entry = entries.firstOrNull { it.name == MANIFEST_ENTRY_NAME }
      ?: error("Target entry $MANIFEST_ENTRY_NAME not found")
    validateManifest(entry)
    val header = ByteBuffer.wrap(readRange(entry.localHeaderOffset, LOCAL_FILE_HEADER_FIXED_SIZE))
      .order(ByteOrder.LITTLE_ENDIAN)
    require(header.int == LOCAL_FILE_HEADER_SIGNATURE_INT) { "Invalid local header signature" }
    val method = header.getShort(8).toInt() and 0xFFFF
    val nameLength = header.getShort(26).toInt() and 0xFFFF
    val extraLength = header.getShort(28).toInt() and 0xFFFF
    val dataStart = entry.localHeaderOffset + LOCAL_FILE_HEADER_FIXED_SIZE + nameLength + extraLength
    val manifest = decompressEntry(readRange(dataStart, entry.compressedSize), method)
    return PreviewArchive(manifest, parseElfFiles(entries))
  }

  data class EocdInfo(
    val centralDirectorySize: Long,
    val centralDirectoryOffset: Long,
    val totalEntries: Int,
    val comment: String
  )

  private fun parseEocd(eocdBytes: ByteArray): EocdInfo {
    val buffer = ByteBuffer.wrap(eocdBytes).order(ByteOrder.LITTLE_ENDIAN)

    val signature = buffer.int
    require(signature == EOCD_SIGNATURE_INT) { "Invalid EOCD signature: 0x${signature.toString(16)}" }

    buffer.short // disk number
    buffer.short // start disk number
    buffer.short // entries on this disk
    val totalEntries = buffer.short.toInt() and 0xFFFF
    val cdSize = buffer.int.toLong() and 0xFFFFFFFFL
    val cdOffset = buffer.int.toLong() and 0xFFFFFFFFL
    val commentLength = buffer.short.toInt() and 0xFFFF

    val commentBytes = ByteArray(commentLength)
    if (commentLength > 0) buffer.get(commentBytes)

    val comment = commentBytes.toString(Charsets.UTF_8)

    return EocdInfo(
      centralDirectorySize = cdSize,
      centralDirectoryOffset = cdOffset,
      totalEntries = totalEntries,
      comment = comment
    )
  }

  internal fun findEocdOffset(bytes: ByteArray): Int? {
    for (i in bytes.size - EOCD_MIN_SIZE downTo 0) {
      if (!bytes.matchesAt(i, EOCD_SIGNATURE)) continue
      val commentLength = ByteBuffer.wrap(bytes, i + 20, 2)
        .order(ByteOrder.LITTLE_ENDIAN)
        .short.toInt() and 0xFFFF
      if (i + EOCD_MIN_SIZE + commentLength == bytes.size) {
        Timber.d("EOCD signature found at offset %d", i)
        return i
      }
    }
    Timber.w("EOCD signature not found in provided bytes")
    return null
  }

  private fun resolveDirectoryInfo(
    bytes: ByteArray,
    absoluteStart: Long,
    fetchRecord: (Long) -> ByteArray
  ): EocdInfo {
    val eocdOffset = findEocdOffset(bytes) ?: error("EOCD signature not found")
    val eocd = parseEocd(bytes.copyOfRange(eocdOffset, bytes.size))
    val needsZip64 = eocd.totalEntries == ZIP32_MAX_ENTRIES ||
      eocd.centralDirectorySize == ZIP32_MAX_VALUE ||
      eocd.centralDirectoryOffset == ZIP32_MAX_VALUE
    if (!needsZip64) return eocd

    val locatorOffset = eocdOffset - ZIP64_LOCATOR_SIZE
    require(locatorOffset >= 0 && bytes.matchesAt(locatorOffset, ZIP64_LOCATOR_SIGNATURE)) {
      "ZIP64 EOCD locator is missing"
    }
    val locator = ByteBuffer.wrap(bytes, locatorOffset, ZIP64_LOCATOR_SIZE).order(ByteOrder.LITTLE_ENDIAN)
    locator.int
    locator.int
    val recordOffset = locator.long
    locator.int
    require(recordOffset >= 0) { "Invalid ZIP64 EOCD offset" }

    val relativeRecordOffset = recordOffset - absoluteStart
    val recordBytes = if (
      relativeRecordOffset >= 0 &&
      relativeRecordOffset + ZIP64_EOCD_MIN_SIZE <= bytes.size
    ) {
      bytes.copyOfRange(
        relativeRecordOffset.toInt(),
        relativeRecordOffset.toInt() + ZIP64_EOCD_MIN_SIZE
      )
    } else {
      fetchRecord(recordOffset)
    }
    return parseZip64Eocd(recordBytes)
  }

  internal fun parseZip64Eocd(bytes: ByteArray): EocdInfo {
    require(bytes.size >= ZIP64_EOCD_MIN_SIZE) { "ZIP64 EOCD is truncated" }
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    require(buffer.int == ZIP64_EOCD_SIGNATURE_INT) { "Invalid ZIP64 EOCD signature" }
    buffer.long
    buffer.short
    buffer.short
    buffer.int
    buffer.int
    buffer.long
    val totalEntries = buffer.long
    val cdSize = buffer.long
    val cdOffset = buffer.long
    require(totalEntries in 0..Int.MAX_VALUE.toLong()) { "ZIP64 entry count is too large" }
    require(cdSize >= 0 && cdOffset >= 0) { "Invalid ZIP64 central directory bounds" }
    return EocdInfo(cdSize, cdOffset, totalEntries.toInt(), "")
  }

  private data class CdEntry(
    val name: String,
    val localHeaderOffset: Long,
    val compressedSize: Long,
    val uncompressedSize: Long
  )

  private fun parseCentralDirectory(cdBytes: ByteArray): List<CdEntry> {
    val entries = mutableListOf<CdEntry>()
    var index = 0

    fun remainingFrom(i: Int) = cdBytes.size - i

    while (index + 4 <= cdBytes.size) {
      if (index % 1024 == 0) checkCancelled()
      if (cdBytes[index] != 0x50.toByte() ||
        cdBytes[index + 1] != 0x4B.toByte() ||
        cdBytes[index + 2] != 0x01.toByte() ||
        cdBytes[index + 3] != 0x02.toByte()
      ) {
        index++
        continue
      }

      if (remainingFrom(index) < CENTRAL_DIRECTORY_FIXED_HEADER_SIZE) break

      val buf = ByteBuffer.wrap(cdBytes, index, cdBytes.size - index).order(ByteOrder.LITTLE_ENDIAN)

      val signature = buf.int
      if (signature != CENTRAL_DIRECTORY_SIGNATURE_INT) {
        index++
        continue
      }

      buf.short // versionMadeBy
      buf.short // versionNeeded
      val generalPurposeBitFlag = buf.short.toInt() and 0xFFFF
      buf.short // compression method is read from the local header
      buf.short // lastModTime
      buf.short // lastModDate

      buf.int // crc32
      var compressedSize = buf.int.toLong() and 0xFFFFFFFFL
      var uncompressedSize = buf.int.toLong() and 0xFFFFFFFFL

      val fileNameLength = buf.short.toInt() and 0xFFFF
      val extraFieldLength = buf.short.toInt() and 0xFFFF
      val fileCommentLength = buf.short.toInt() and 0xFFFF

      buf.short // diskNumberStart
      buf.short // internalFileAttr
      buf.int // externalFileAttr
      var localHeaderOffset = buf.int.toLong() and 0xFFFFFFFFL

      val totalEntryLen =
        CENTRAL_DIRECTORY_FIXED_HEADER_SIZE + fileNameLength + extraFieldLength + fileCommentLength
      if (remainingFrom(index) < totalEntryLen) {
        break
      }

      val nameStart = index + CENTRAL_DIRECTORY_FIXED_HEADER_SIZE
      val name = if (fileNameLength > 0) {
        val rawName = cdBytes.copyOfRange(nameStart, nameStart + fileNameLength)
        val useUtf8 = (generalPurposeBitFlag and (1 shl 11)) != 0
        runCatching {
          if (useUtf8) {
            String(rawName, Charsets.UTF_8)
          } else {
            // Legacy ZIP archives usually use CP437 (IBM437)
            String(rawName, Charset.forName("Cp437"))
          }
        }.getOrElse { failure ->
          if (failure !is Exception) throw failure
          // Fallback to UTF-8
          String(rawName, Charsets.UTF_8)
        }
      } else {
        ""
      }

      val extraStart = nameStart + fileNameLength
      val rawExtra = if (extraFieldLength > 0) {
        cdBytes.copyOfRange(extraStart, extraStart + extraFieldLength)
      } else {
        ByteArray(0)
      }

      if (compressedSize == 0xFFFFFFFFL || uncompressedSize == 0xFFFFFFFFL || localHeaderOffset == 0xFFFFFFFFL) {
        var exIndex = 0
        while (exIndex + 4 <= rawExtra.size) {
          val headerId =
            (rawExtra[exIndex].toInt() and 0xFF) or ((rawExtra[exIndex + 1].toInt() and 0xFF) shl 8)
          val dataSize =
            (rawExtra[exIndex + 2].toInt() and 0xFF) or ((rawExtra[exIndex + 3].toInt() and 0xFF) shl 8)
          val dataStart = exIndex + 4
          if (dataStart + dataSize > rawExtra.size) break

          if (headerId == 0x0001) {
            val zip64Buf =
              ByteBuffer.wrap(rawExtra, dataStart, dataSize).order(ByteOrder.LITTLE_ENDIAN)
            runCatching {
              var ptr = 0
              if (uncompressedSize == 0xFFFFFFFFL && ptr + 8 <= dataSize) {
                uncompressedSize = zip64Buf.long
                ptr += 8
              }
              if (compressedSize == 0xFFFFFFFFL && ptr + 8 <= dataSize) {
                compressedSize = zip64Buf.long
                ptr += 8
              }
              if (localHeaderOffset == 0xFFFFFFFFL && ptr + 8 <= dataSize) {
                localHeaderOffset = zip64Buf.long
                ptr += 8
              }
            }.getOrElse { failure ->
              if (failure !is Exception) throw failure
              Unit
            }
          }

          exIndex += 4 + dataSize
        }
      }

      checkCancelled()
      require(entries.size < MAX_DIRECTORY_ENTRIES) { "Too many ZIP entries for preview" }
      entries.add(
        CdEntry(
          name = name,
          localHeaderOffset = localHeaderOffset,
          compressedSize = compressedSize,
          uncompressedSize = uncompressedSize
        )
      )

      index += totalEntryLen
    }

    return entries
  }

  private fun decompressEntry(compressedData: ByteArray, method: Int): ByteArray = when (method) {
    0 -> compressedData.also { require(it.size <= MAX_MANIFEST_BYTES) { "Manifest exceeds preview budget" } }

    8 -> if (compressedData.isEmpty()) {
      ByteArray(0)
    } else {
      val inflater = Inflater(true)
      try {
        InflaterInputStream(compressedData.inputStream(), inflater).use {
          readPreviewBytes(it, MAX_MANIFEST_BYTES, checkCancelled)
        }
      } finally {
        inflater.end()
      }
    }

    else -> error("Unsupported compression method: $method")
  }

  private fun validateDirectory(eocd: EocdInfo, archiveLength: Long) {
    require(eocd.centralDirectorySize in 0..MAX_RANGE_BYTES.toLong()) { "Central directory exceeds preview budget" }
    require(eocd.totalEntries in 0..MAX_DIRECTORY_ENTRIES) { "Too many ZIP entries for preview" }
    require(
      eocd.centralDirectoryOffset in 0..archiveLength &&
        eocd.centralDirectorySize <= archiveLength - eocd.centralDirectoryOffset
    ) { "Invalid central directory bounds" }
  }

  private fun validateManifest(entry: CdEntry) {
    require(
      entry.compressedSize in 0..MAX_MANIFEST_BYTES.toLong() &&
        entry.uncompressedSize in 0..MAX_MANIFEST_BYTES.toLong()
    ) { "Manifest exceeds preview budget" }
  }

  private fun parseElfFiles(cdEntries: List<CdEntry>): Map<Int, List<Pair<String, Int>>> {
    val elfMap = mutableMapOf<Int, MutableList<Pair<String, Int>>>()
    cdEntries.forEach {
      checkCancelled()
      val name = it.name
      if (!name.startsWith("lib/") || !name.endsWith(".so")) {
        return@forEach
      }
      val secondSlash = name.indexOf('/', startIndex = 4)
      if (secondSlash == -1 || name.indexOf('/', startIndex = secondSlash + 1) != -1) {
        return@forEach
      }
      val abiName = name.substring(4, secondSlash)
      val abi = STRING_ABI_MAP[abiName] ?: return@forEach
      val elfSize = it.uncompressedSize.toInt()
      val soName = name.substring(secondSlash + 1)
      elfMap.getOrPut(abi) { mutableListOf() }
        .add(Pair(soName, elfSize))
    }
    return elfMap
  }

  companion object {
    private const val MANIFEST_ENTRY_NAME = "AndroidManifest.xml"
    private const val EOCD_MIN_SIZE = 22
    private const val ZIP64_LOCATOR_SIZE = 20
    private const val ZIP64_EOCD_MIN_SIZE = 56
    const val EOCD_PROBE_BYTES = 65557L + ZIP64_LOCATOR_SIZE + ZIP64_EOCD_MIN_SIZE
    private const val ZIP32_MAX_ENTRIES = 0xFFFF
    private const val ZIP32_MAX_VALUE = 0xFFFFFFFFL

    // Bound only preview structures, never the complete APK streamed to disk.
    const val MAX_RANGE_BYTES = 32 * 1024 * 1024
    private const val MAX_MANIFEST_BYTES = 16 * 1024 * 1024
    private const val MAX_DIRECTORY_ENTRIES = 250_000
    private const val CENTRAL_DIRECTORY_FIXED_HEADER_SIZE = 46
    private const val LOCAL_FILE_HEADER_FIXED_SIZE = 30L
    private val EOCD_SIGNATURE =
      byteArrayOf(0x50.toByte(), 0x4B.toByte(), 0x05.toByte(), 0x06.toByte())
    private const val EOCD_SIGNATURE_INT = 0x06054b50
    private val ZIP64_LOCATOR_SIGNATURE = byteArrayOf(0x50, 0x4B, 0x06, 0x07)
    private const val ZIP64_EOCD_SIGNATURE_INT = 0x06064b50
    private const val CENTRAL_DIRECTORY_SIGNATURE_INT = 0x02014b50
    private const val LOCAL_FILE_HEADER_SIGNATURE_INT = 0x04034b50
  }
}

private fun ByteArray.matchesAt(offset: Int, expected: ByteArray): Boolean {
  if (offset < 0 || offset + expected.size > size) return false
  return expected.indices.all { this[offset + it] == expected[it] }
}

internal fun readPreviewBytes(input: InputStream, budget: Int, checkCancelled: () -> Unit): ByteArray {
  val output = ByteArrayOutputStream(minOf(DEFAULT_BUFFER_SIZE, budget))
  val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
  while (true) {
    checkCancelled()
    val count = input.read(buffer, 0, minOf(buffer.size, budget - output.size() + 1))
    if (count < 0) break
    require(count <= budget - output.size()) { "Response exceeds preview budget" }
    output.write(buffer, 0, count)
  }
  return output.toByteArray()
}
