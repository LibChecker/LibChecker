package com.absinthe.libchecker.utils.dex

import androidx.core.util.Pools
import com.absinthe.libchecker.utils.apk.readUInt16Le
import com.absinthe.libchecker.utils.apk.readUInt32Le
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipEntry

/** Reads the few central-directory fields needed by a live comparison from a PackageManager-owned APK. */
internal object InstalledApkDirectory {
  data class Stats(
    val dex: List<DexEntryInfo>,
    val resources: List<ResourceEntryInfo>,
    val libraries: List<ZipEntry>?
  )

  private val windows = Pools.SynchronizedPool<ByteArray>(4)
  private const val WINDOW_SIZE = 32 * 1024
  internal const val MAX_INDEXED_LIBRARIES = 4096
  private const val COMPRESSED_HEADER_PREFIX = 1024L

  fun read(source: DexStatsCollector.DexSource, remainingDexEntries: Int, nativeBudget: Int = MAX_INDEXED_LIBRARIES): Stats? = try {
    RandomAccessFile(source.path, "r").use { file ->
      read(file, source.name, remainingDexEntries, nativeBudget)
    }
  } catch (_: IOException) {
    null
  } catch (_: IllegalArgumentException) {
    null
  } catch (_: SecurityException) {
    null
  }

  private fun read(file: RandomAccessFile, source: String, remainingDexEntries: Int, nativeBudget: Int): Stats? {
    val end = file.length() - ZipEntry.ENDHDR
    if (end < 0) return null
    val footer = ByteArray(ZipEntry.ENDHDR)
    file.seek(end)
    file.readFully(footer)
    if (footer.readUInt32Le(0) != ZipEntry.ENDSIG) return null
    val count = footer.readUInt16Le(ZipEntry.ENDTOT)
    val size = footer.readUInt32Le(ZipEntry.ENDSIZ)
    val offset = footer.readUInt32Le(ZipEntry.ENDOFF)
    // ZIP64, spanning, comments and nonstandard directory layouts use ZipFileCompat.
    if (footer.readUInt32Le(4) != 0L || count == 0xffff || footer.readUInt16Le(ZipEntry.ENDSUB) != count ||
      footer.readUInt16Le(ZipEntry.ENDCOM) != 0 || offset + size != end
    ) {
      return null
    }

    if (count == 0) return if (size == 0L) Stats(emptyList(), emptyList(), emptyList()) else null
    if (size > Int.MAX_VALUE - ZipEntry.ENDHDR || size < count.toLong() * ZipEntry.CENHDR) return null
    val window = windows.acquire() ?: ByteArray(WINDOW_SIZE)
    return try {
      readEntries(file, source, remainingDexEntries, offset, end, count, window, nativeBudget)
    } finally {
      windows.release(window)
    }
  }

  private fun readEntries(
    file: RandomAccessFile,
    source: String,
    remainingDexEntries: Int,
    offset: Long,
    end: Long,
    count: Int,
    window: ByteArray,
    nativeBudget: Int
  ): Stats? {
    // A hash collision also falls back. This needs no retained filenames and never accepts
    // a duplicate that the platform ZIP reader might reject or resolve differently.
    val seenNames = IntArray(Integer.highestOneBit((count - 1).coerceAtLeast(1)) * 4)
    val dex = mutableListOf<DexEntryInfo>()
    var libs: MutableList<ZipEntry>? = mutableListOf()
    var resource: ResourceEntryInfo? = null
    var windowStart = -1L
    var windowEnd = -1L
    var cursor = offset
    fun windowIndex(length: Int): Int {
      if (length > window.size || cursor + length > end) return -1
      if (cursor < windowStart || cursor + length > windowEnd) {
        file.seek(cursor)
        val read = minOf(end - cursor, window.size.toLong()).toInt()
        file.readFully(window, 0, read)
        windowStart = cursor
        windowEnd = cursor + read
      }
      return (cursor - windowStart).toInt()
    }
    repeat(count) {
      val header = windowIndex(ZipEntry.CENHDR)
      if (header < 0 || window.readUInt32Le(header) != ZipEntry.CENSIG) return null
      val method = window.readUInt16Le(header + ZipEntry.CENHOW)
      if ((method != ZipEntry.STORED && method != ZipEntry.DEFLATED) ||
        window.readUInt16Le(header + ZipEntry.CENFLG) and 0x080e.inv() != 0 || window.readUInt16Le(header + ZipEntry.CENDSK) != 0
      ) {
        return null
      }
      val nameSize = window.readUInt16Le(header + ZipEntry.CENNAM)
      val extraSize = window.readUInt16Le(header + ZipEntry.CENEXT)
      if (window.readUInt16Le(header + ZipEntry.CENCOM) != 0 || window.readUInt32Le(header + ZipEntry.CENLEN) == 0xffffffffL ||
        window.readUInt32Le(header + ZipEntry.CENOFF) + ZipEntry.LOCHDR + window.readUInt32Le(header + ZipEntry.CENSIZ) > offset
      ) {
        return null
      }
      val recordSize = ZipEntry.CENHDR + nameSize + extraSize
      val next = cursor + recordSize
      if (nameSize == 0 || next > end) return null
      val record = windowIndex(recordSize)
      if (record < 0) return null
      val nameStart = record + ZipEntry.CENHDR
      val nameEnd = nameStart + nameSize
      if (!window.hasOnlyPaddingFields(nameEnd, nameEnd + extraSize)) return null
      // ZipFile.getEntry may match a directory after appending '/'. Preserve that
      // behaviour for ambiguous resource-table names via the original reader.
      if (nameSize == "resources.arsc/".length && window.matchesAscii(nameStart, "resources.arsc/")) return null
      if (!seenNames.recordPlainName(window, nameStart, nameEnd)) return null
      when {
        nameSize >= 11 && window.matchesAscii(nameStart, "classes") && window.matchesAscii(nameEnd - 4, ".dex") -> {
          val name = window.decodeToString(nameStart, nameEnd)
          if (DexArchiveScanner.isDexEntryName(name)) {
            val bytes = window.readUInt32Le(record + ZipEntry.CENLEN)
            if (dex.size >= remainingDexEntries || bytes > DexStatsCollector.MAX_DEX_ENTRY_SIZE) return null
            val classes = readClassCount(file, window, record, name, bytes, offset) ?: return null
            dex.add(DexEntryInfo("$source/$name", bytes, classes, window.readUInt32Le(record + ZipEntry.CENCRC)))
          }
        }

        nameSize == "resources.arsc".length && window.matchesAscii(nameStart, "resources.arsc") -> {
          val bytes = window.readUInt32Le(record + ZipEntry.CENLEN)
          if (resource != null || bytes > DexStatsCollector.MAX_RESOURCES_SIZE) return null
          resource = ResourceEntryInfo("$source/resources.arsc", bytes, window.readUInt32Le(record + ZipEntry.CENCRC))
        }

        nameSize >= 7 && window.matchesAscii(nameStart, "lib/") && window.matchesAscii(nameEnd - 3, ".so") -> {
          val bytes = window.readUInt32Le(record + ZipEntry.CENLEN)
          if (bytes == 0xffffffffL) return null
          if (libs?.size == nativeBudget) libs = null
          libs?.add(ZipEntry(window.decodeToString(nameStart, nameEnd)).apply { this.size = bytes })
        }
      }
      cursor = next
    }
    if (cursor != end || dex.distinctBy { it.name }.size != dex.size) return null
    return Stats(dex, listOfNotNull(resource), libs)
  }

  private fun ByteArray.hasOnlyPaddingFields(start: Int, end: Int): Boolean {
    var pos = start
    while (pos < end) {
      if (end - pos < 4) return false
      val type = readUInt16Le(pos)
      val length = readUInt16Le(pos + 2)
      // The JAR marker and APK alignment padding do not change names, sizes or local offsets.
      if (type != 0xd935 && (type != 0xcafe || length != 0)) return false
      pos += 4 + length
    }
    return pos == end
  }

  private fun IntArray.recordPlainName(bytes: ByteArray, start: Int, end: Int): Boolean {
    if (bytes[start] == '/'.code.toByte()) return false
    var hash = -3750763034362895579L // FNV-1a offset basis.
    var dot = false
    for (i in start until end) {
      val value = bytes[i].toInt()
      if (value <= 0 || value == '\\'.code || (dot && value == '.'.code)) return false
      dot = value == '.'.code
      hash = (hash xor value.toLong()) * 1099511628211L
    }
    val fingerprint = (hash ushr 32).toInt()
    if (fingerprint == 0) return false
    val mask = size - 1
    var slot = (hash.toInt() xor fingerprint) and mask
    repeat(64) {
      val present = this[slot]
      if (present == 0) {
        this[slot] = fingerprint
        return true
      }
      if (present == fingerprint) return false
      slot = (slot + 1) and mask
    }
    return false
  }

  private fun ByteArray.matchesAscii(offset: Int, value: String): Boolean {
    for (i in value.indices) if (this[offset + i].toInt() != value[i].code) return false
    return true
  }

  private fun readClassCount(file: RandomAccessFile, central: ByteArray, record: Int, name: String, size: Long, directoryOffset: Long): Int? {
    val offset = central.readUInt32Le(record + ZipEntry.CENOFF)
    val compressed = central.readUInt32Le(record + ZipEntry.CENSIZ)
    val method = central.readUInt16Le(record + ZipEntry.CENHOW)
    if (offset + ZipEntry.LOCHDR > directoryOffset || central.readUInt16Le(record + ZipEntry.CENFLG) and 1 != 0 ||
      (method != ZipEntry.STORED && method != ZipEntry.DEFLATED)
    ) {
      return null
    }
    val local = ByteArray(ZipEntry.LOCHDR)
    file.seek(offset)
    file.readFully(local)
    if (local.readUInt32Le(0) != ZipEntry.LOCSIG ||
      local.readUInt16Le(ZipEntry.LOCFLG) != central.readUInt16Le(record + ZipEntry.CENFLG) ||
      local.readUInt16Le(ZipEntry.LOCHOW) != method || local.readUInt16Le(ZipEntry.LOCNAM) != name.length
    ) {
      return null
    }
    val localName = ByteArray(name.length)
    file.readFully(localName)
    if (!localName.matchesAscii(0, name)) return null
    val data = offset + ZipEntry.LOCHDR + name.length + local.readUInt16Le(ZipEntry.LOCEXT)
    if (data + compressed > directoryOffset || (method == ZipEntry.STORED && compressed != size)) return null

    // Most DEX headers fit within the first compressed kilobyte. Longer prefixes fall back
    // to the ordinary ZIP stream; never inflate or allocate an entire DEX for a class count.
    val prefix = ByteArray(minOf(compressed, if (method == ZipEntry.STORED) StreamingDexClassScanner.MAX_HEADER_SIZE.toLong() else COMPRESSED_HEADER_PREFIX).toInt())
    file.seek(data)
    file.readFully(prefix)
    if (method == ZipEntry.STORED) return StreamingDexClassScanner.countClasses(prefix.inputStream(), size)
    val inflater = Inflater(true)
    return try {
      InflaterInputStream(prefix.inputStream(), inflater).use { StreamingDexClassScanner.countClasses(it, size) }
    } finally {
      inflater.end()
    }
  }
}
