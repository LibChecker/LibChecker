package com.absinthe.libchecker.utils.apk

import android.os.Trace
import java.io.File
import java.util.zip.ZipEntry
import kotlinx.coroutines.CancellationException
import okio.ByteString.Companion.encodeUtf8
import okio.buffer
import okio.source
import org.apache.commons.compress.archivers.zip.ZipFile
import timber.log.Timber

internal object ZipDataOffsetReader {

  fun storedLibraries(file: File): Map<LongRange, String> {
    val result = mutableMapOf<LongRange, String>()
    scanDirectory(file, requested = null, checkCancelled = {}) { name, start, size ->
      if (size == ZIP_UINT32_MAX) return readWithZip64Sizes(file)
      result[start until start + size] = name.substringAfterLast('/')
    }
    return result
  }

  // Without an explicit name set, index only stored libraries in an installed APK.
  // Stream the directory separately so local header seeks never disturb the buffer.
  private inline fun scanDirectory(
    file: File,
    requested: MutableSet<String>?,
    checkCancelled: () -> Unit,
    accept: (String, Long, Long) -> Unit
  ) {
    FileSeekableInput(file).use { input ->
      val end = input.findEndOfCentralDirectoryOffset()
      if (end < 0L) return
      val eocd = ByteArray(ZIP_EOCD_MIN_SIZE)
      input.position = end
      input.readFully(eocd)
      val directory = input.readCentralDirectoryLocation(end, eocd) ?: return
      val header = ByteArray(ZIP_CENTRAL_DIRECTORY_FIXED_SIZE)
      var remaining = directory.size
      file.inputStream().use { stream ->
        stream.channel.position(directory.offset)
        stream.source().buffer().use { entries ->
          while (remaining >= header.size && requested?.isEmpty() != true) {
            checkCancelled()
            entries.readFully(header)
            if (header.readUInt32Le(0) != ZIP_CENTRAL_DIRECTORY_SIGNATURE) break
            val nameSize = header.readUInt16Le(ZIP_CENTRAL_DIRECTORY_NAME_SIZE_OFFSET)
            val extraSize = header.readUInt16Le(ZIP_CENTRAL_DIRECTORY_EXTRA_SIZE_OFFSET)
            val commentSize = header.readUInt16Le(ZIP_CENTRAL_DIRECTORY_COMMENT_SIZE_OFFSET)
            val variable = nameSize + extraSize + commentSize
            remaining -= header.size + variable
            if (remaining < 0) break
            if (requested == null && (header.readUInt16Le(10) != ZipEntry.STORED || nameSize < 7 || !entries.rangeEquals(0, LIB_PREFIX))) {
              entries.skip(variable.toLong())
              continue
            }
            val name = entries.readUtf8(nameSize.toLong())
            val wanted = requested?.contains(name) ?: name.endsWith(".so")
            if (!wanted) {
              entries.skip((extraSize + commentSize).toLong())
              continue
            }
            val extra = entries.readByteArray(extraSize.toLong())
            entries.skip(commentSize.toLong())
            val offset = header.readLocalHeaderOffset(extra) ?: continue
            val start = input.readLocalDataOffset(offset)
            val size = header.readUInt32Le(ZIP_CENTRAL_DIRECTORY_UNCOMPRESSED_SIZE_OFFSET)
            if (start <= 0 || (requested == null && size != ZIP_UINT32_MAX && size > input.size - start)) continue
            accept(name, start, size)
            requested?.remove(name)
          }
        }
      }
    }
  }

  private val LIB_PREFIX = "lib/".encodeUtf8()

  private fun readWithZip64Sizes(file: File): Map<LongRange, String> {
    val sizes = java.util.zip.ZipFile(file).use { zip ->
      zip.entries().asSequence().filter {
        it.method == ZipEntry.STORED && it.name.startsWith("lib/") && it.name.endsWith(".so")
      }.associate { it.name to it.size }
    }
    if (sizes.isEmpty()) return emptyMap()
    return readFromCentralDirectory(file, sizes.keys).entries.associate { (entry, start) ->
      (start until start + sizes.getValue(entry)) to entry.substringAfterLast('/')
    }
  }

  fun read(file: File, entryNames: Set<String>, checkCancelled: () -> Unit = {}): Map<String, Long> {
    checkCancelled()
    if (entryNames.isEmpty()) {
      return emptyMap()
    }
    val offsets = traceSection(TRACE_ZIP_DATA_OFFSET_CENTRAL_DIRECTORY) {
      readFromCentralDirectory(file, entryNames, checkCancelled)
    }
    if (offsets.keys.containsAll(entryNames)) {
      return offsets
    }
    return readWithApache(file, entryNames, checkCancelled)
  }

  internal fun readFromCentralDirectory(file: File, entryNames: Set<String>, checkCancelled: () -> Unit = {}): Map<String, Long> {
    return runCatching {
      val offsets = mutableMapOf<String, Long>()
      scanDirectory(file, entryNames.toMutableSet(), checkCancelled) { name, start, _ ->
        offsets[name] = start
      }
      offsets
    }.onFailure {
      if (it is CancellationException) throw it
      Timber.w(it, "Failed to read ZIP data offsets from ${file.absolutePath}")
    }.getOrDefault(emptyMap())
  }

  private fun readWithApache(file: File, entryNames: Set<String>, checkCancelled: () -> Unit): Map<String, Long> {
    return traceSection(TRACE_ZIP_DATA_OFFSET_APACHE) {
      runCatching {
        // The default builder resolves local headers and initializes each entry's data offset.
        ZipFile.Builder().setFile(file).get().use { zipFile ->
          entryNames.associateWith { entryName ->
            checkCancelled()
            val entry = zipFile.getEntry(entryName)
              ?: throw IllegalArgumentException("ZIP entry $entryName was not found in ${file.absolutePath}")
            entry.dataOffset
          }
        }
      }.onFailure {
        if (it is CancellationException) throw it
        Timber.w(it, "Failed to read ZIP data offsets with Commons Compress from ${file.absolutePath}")
      }.getOrDefault(emptyMap())
    }
  }

  private inline fun <T> traceSection(sectionName: String, block: () -> T): T {
    Trace.beginSection(sectionName)
    return try {
      block()
    } finally {
      Trace.endSection()
    }
  }

  private fun SeekableInput.findEndOfCentralDirectoryOffset(): Long {
    val fileSize = size
    val searchSize = minOf(fileSize, ZIP_EOCD_MAX_SEARCH_SIZE.toLong()).toInt()
    if (searchSize < ZIP_EOCD_MIN_SIZE) {
      return -1L
    }
    val buffer = ByteArray(searchSize)
    position = fileSize - searchSize
    readFully(buffer)
    for (offset in searchSize - ZIP_EOCD_MIN_SIZE downTo 0) {
      if (
        buffer.readUInt32Le(offset) == ZIP_EOCD_SIGNATURE &&
        offset + ZIP_EOCD_MIN_SIZE + buffer.readUInt16Le(offset + ZIP_EOCD_COMMENT_SIZE_OFFSET) == searchSize
      ) {
        return fileSize - searchSize + offset
      }
    }
    return -1L
  }

  private fun SeekableInput.readCentralDirectoryLocation(
    eocdOffset: Long,
    eocd: ByteArray
  ): CentralDirectoryLocation? {
    val size = eocd.readUInt32Le(ZIP_EOCD_CENTRAL_DIRECTORY_SIZE_OFFSET)
    val offset = eocd.readUInt32Le(ZIP_EOCD_CENTRAL_DIRECTORY_OFFSET_OFFSET)
    if (size != ZIP_UINT32_MAX && offset != ZIP_UINT32_MAX) {
      return CentralDirectoryLocation(offset, size)
    }
    if (eocdOffset < ZIP64_EOCD_LOCATOR_SIZE) {
      return null
    }

    val locator = ByteArray(ZIP64_EOCD_LOCATOR_SIZE)
    position = eocdOffset - ZIP64_EOCD_LOCATOR_SIZE
    readFully(locator)
    if (locator.readUInt32Le(0) != ZIP64_EOCD_LOCATOR_SIGNATURE) {
      return null
    }
    val zip64EocdOffset = locator.readUInt64Le(ZIP64_EOCD_LOCATOR_OFFSET) ?: return null
    val zip64Eocd = ByteArray(ZIP64_EOCD_MIN_SIZE)
    position = zip64EocdOffset
    readFully(zip64Eocd)
    if (
      zip64Eocd.readUInt32Le(0) != ZIP64_EOCD_SIGNATURE ||
      (zip64Eocd.readUInt64Le(ZIP64_EOCD_RECORD_SIZE_OFFSET) ?: return null) < ZIP64_EOCD_MIN_RECORD_SIZE
    ) {
      return null
    }
    return CentralDirectoryLocation(
      offset = zip64Eocd.readUInt64Le(ZIP64_EOCD_CENTRAL_DIRECTORY_OFFSET_OFFSET) ?: return null,
      size = zip64Eocd.readUInt64Le(ZIP64_EOCD_CENTRAL_DIRECTORY_SIZE_OFFSET) ?: return null
    )
  }

  private fun ByteArray.readLocalHeaderOffset(extra: ByteArray): Long? {
    val legacyOffset = readUInt32Le(ZIP_CENTRAL_DIRECTORY_LOCAL_HEADER_OFFSET)
    if (legacyOffset != ZIP_UINT32_MAX) {
      return legacyOffset
    }
    var extraOffset = 0
    while (extraOffset + ZIP_EXTRA_FIELD_HEADER_SIZE <= extra.size) {
      val headerId = extra.readUInt16Le(extraOffset)
      val dataSize = extra.readUInt16Le(extraOffset + 2)
      val dataOffset = extraOffset + ZIP_EXTRA_FIELD_HEADER_SIZE
      val nextOffset = dataOffset + dataSize
      if (nextOffset > extra.size) {
        return null
      }
      if (headerId == ZIP64_EXTRA_FIELD_ID) {
        var valueOffset = dataOffset
        if (readUInt32Le(ZIP_CENTRAL_DIRECTORY_UNCOMPRESSED_SIZE_OFFSET) == ZIP_UINT32_MAX) {
          valueOffset += Long.SIZE_BYTES
        }
        if (readUInt32Le(ZIP_CENTRAL_DIRECTORY_COMPRESSED_SIZE_OFFSET) == ZIP_UINT32_MAX) {
          valueOffset += Long.SIZE_BYTES
        }
        return extra.readUInt64Le(valueOffset)
      }
      extraOffset = nextOffset
    }
    return null
  }

  private fun SeekableInput.readLocalDataOffset(localHeaderOffset: Long): Long {
    val header = ByteArray(ZIP_LOCAL_FILE_HEADER_FIXED_SIZE)
    position = localHeaderOffset
    readFully(header)
    if (header.readUInt32Le(0) != ZIP_LOCAL_FILE_HEADER_SIGNATURE) {
      return -1L
    }
    val nameSize = header.readUInt16Le(ZIP_LOCAL_FILE_HEADER_NAME_SIZE_OFFSET)
    val extraSize = header.readUInt16Le(ZIP_LOCAL_FILE_HEADER_EXTRA_SIZE_OFFSET)
    return localHeaderOffset + ZIP_LOCAL_FILE_HEADER_FIXED_SIZE + nameSize + extraSize
  }

  private fun ByteArray.readUInt64Le(offset: Int): Long? {
    if (offset < 0 || offset + Long.SIZE_BYTES > size || this[offset + 7].toInt() and 0x80 != 0) {
      return null
    }
    var result = 0L
    for (index in 0 until Long.SIZE_BYTES) {
      result = result or ((this[offset + index].toLong() and 0xff) shl (index * 8))
    }
    return result
  }

  private data class CentralDirectoryLocation(
    val offset: Long,
    val size: Long
  )

  private const val ZIP_EOCD_SIGNATURE = 0x06054b50L
  private const val ZIP_EOCD_MIN_SIZE = 22
  private const val ZIP_EOCD_MAX_SEARCH_SIZE = ZIP_EOCD_MIN_SIZE + 0xffff
  private const val ZIP_EOCD_CENTRAL_DIRECTORY_SIZE_OFFSET = 12
  private const val ZIP_EOCD_CENTRAL_DIRECTORY_OFFSET_OFFSET = 16
  private const val ZIP_EOCD_COMMENT_SIZE_OFFSET = 20
  private const val ZIP64_EOCD_LOCATOR_SIGNATURE = 0x07064b50L
  private const val ZIP64_EOCD_LOCATOR_SIZE = 20
  private const val ZIP64_EOCD_LOCATOR_OFFSET = 8
  private const val ZIP64_EOCD_SIGNATURE = 0x06064b50L
  private const val ZIP64_EOCD_MIN_SIZE = 56
  private const val ZIP64_EOCD_MIN_RECORD_SIZE = 44L
  private const val ZIP64_EOCD_RECORD_SIZE_OFFSET = 4
  private const val ZIP64_EOCD_CENTRAL_DIRECTORY_SIZE_OFFSET = 40
  private const val ZIP64_EOCD_CENTRAL_DIRECTORY_OFFSET_OFFSET = 48
  private const val ZIP_CENTRAL_DIRECTORY_SIGNATURE = 0x02014b50L
  private const val ZIP_CENTRAL_DIRECTORY_FIXED_SIZE = 46
  private const val ZIP_CENTRAL_DIRECTORY_COMPRESSED_SIZE_OFFSET = 20
  private const val ZIP_CENTRAL_DIRECTORY_UNCOMPRESSED_SIZE_OFFSET = 24
  private const val ZIP_CENTRAL_DIRECTORY_NAME_SIZE_OFFSET = 28
  private const val ZIP_CENTRAL_DIRECTORY_EXTRA_SIZE_OFFSET = 30
  private const val ZIP_CENTRAL_DIRECTORY_COMMENT_SIZE_OFFSET = 32
  private const val ZIP_CENTRAL_DIRECTORY_LOCAL_HEADER_OFFSET = 42
  private const val ZIP_LOCAL_FILE_HEADER_SIGNATURE = 0x04034b50L
  private const val ZIP_LOCAL_FILE_HEADER_FIXED_SIZE = 30
  private const val ZIP_LOCAL_FILE_HEADER_NAME_SIZE_OFFSET = 26
  private const val ZIP_LOCAL_FILE_HEADER_EXTRA_SIZE_OFFSET = 28
  private const val ZIP_EXTRA_FIELD_HEADER_SIZE = 4
  private const val ZIP64_EXTRA_FIELD_ID = 0x0001
  private const val ZIP_UINT32_MAX = 0xffffffffL
  private const val TRACE_ZIP_DATA_OFFSET_APACHE = "LC ZipDataOffset apache"
  private const val TRACE_ZIP_DATA_OFFSET_CENTRAL_DIRECTORY = "LC ZipDataOffset central"
}

internal fun ByteArray.readUInt16Le(offset: Int): Int {
  return (this[offset].toInt() and 0xff) or
    ((this[offset + 1].toInt() and 0xff) shl 8)
}

internal fun ByteArray.readUInt32Le(offset: Int): Long {
  return (this[offset].toLong() and 0xff) or
    ((this[offset + 1].toLong() and 0xff) shl 8) or
    ((this[offset + 2].toLong() and 0xff) shl 16) or
    ((this[offset + 3].toLong() and 0xff) shl 24)
}
