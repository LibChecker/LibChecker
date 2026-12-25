package com.absinthe.libchecker.utils.apk

import com.absinthe.libchecker.utils.traceSection
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import kotlinx.coroutines.CancellationException
import org.apache.commons.compress.archivers.zip.ZipFile
import timber.log.Timber

internal object ZipDataOffsetReader {

  fun storedLibraries(file: File): Map<LongRange, String> {
    val result = mutableMapOf<LongRange, String>()
    scanDirectory(file, requested = null, checkCancelled = {}) { name, start, size ->
      if (size == ZIP32_MAX) return readWithZip64Sizes(file)
      result[start until start + size] = name.substringAfterLast('/')
    }
    return result
  }

  // Read only selected local headers. The next window always seeks to the directory cursor.
  private inline fun scanDirectory(
    file: File,
    requested: MutableSet<String>?,
    checkCancelled: () -> Unit,
    accept: (String, Long, Long) -> Unit
  ) {
    if (requested?.isEmpty() == true) return
    // Small batches can compare names in place without decoding every unrelated entry.
    val ascii = requested?.takeIf { it.size <= 8 && it.all { name -> name.all { ch -> ch.code < 128 } } }?.toTypedArray()
    RandomAccessFile(file, "r").use { input ->
      val declared = input.zipDirectory() ?: return
      val length = input.length()
      // A short archive may still contain all requested entries before the truncated tail.
      if (declared.offset > length) return
      val available = length - declared.offset
      val directory = if (declared.size <= available) declared else ZipDirectory(declared.offset, available, declared.totalEntries)
      val local = ByteArray(ZipEntry.LOCHDR)
      withDirectoryWindow { bytes ->
        directory.walk(bytes, input, checkCancelled = checkCancelled) { record, start, end, extraEnd ->
          if (requested == null) {
            if (end - start < 7 || bytes.readUInt16Le(record + ZipEntry.CENHOW) != ZipEntry.STORED) return@walk
            if (!bytes.matchesAscii(start, "lib/") || !bytes.matchesAscii(end - 3, ".so")) return@walk
          }
          val name = if (ascii == null) {
            bytes.decodeToString(start, end)
          } else {
            ascii.firstOrNull { it.length == end - start && bytes.matchesAscii(start, it) } ?: return@walk
          }
          if (requested != null && name !in requested) return@walk
          val location = ZipLocation(bytes, record, end, extraEnd)
          val offset = location.offset
          if (!location.hasOffset || offset < 0) return@walk
          input.seek(offset)
          input.readFully(local)
          if (local.readUInt32Le(0) != ZipEntry.LOCSIG) return@walk
          val data = local.localDataOffset(offset)
          val size = bytes.readUInt32Le(record + ZipEntry.CENLEN)
          if (requested == null && size != ZIP32_MAX && size > length - data) return@walk
          accept(name, data, size)
          if (requested != null && requested.remove(name) && requested.isEmpty()) return
        }
      }
    }
  }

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

  private const val TRACE_ZIP_DATA_OFFSET_APACHE = "LC ZipDataOffset apache"
  private const val TRACE_ZIP_DATA_OFFSET_CENTRAL_DIRECTORY = "LC ZipDataOffset central"
}
