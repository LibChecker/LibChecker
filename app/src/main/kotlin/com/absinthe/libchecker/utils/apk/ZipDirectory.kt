package com.absinthe.libchecker.utils.apk

import androidx.core.util.Pools
import java.io.RandomAccessFile
import java.util.zip.ZipEntry

internal const val ZIP32_MAX = 0xffffffffL
internal const val ZIP_TAIL = ZipEntry.ENDHDR + 0xffff
internal const val ZIP64_LOCATOR = 20
internal const val ZIP64_END = 56

internal fun ByteArray.readUInt16Le(offset: Int) = (this[offset].toInt() and 255) or ((this[offset + 1].toInt() and 255) shl 8)

internal fun ByteArray.readUInt32Le(offset: Int): Long {
  val value = (this[offset].toInt() and 255) or ((this[offset + 1].toInt() and 255) shl 8) or
    ((this[offset + 2].toInt() and 255) shl 16) or (this[offset + 3].toInt() shl 24)
  return value.toLong() and ZIP32_MAX
}

internal fun ByteArray.readLongLe(offset: Int) = readUInt32Le(offset) or (readUInt32Le(offset + 4) shl 32)

internal fun ByteArray.matchesAscii(offset: Int, value: String): Boolean {
  for (i in value.indices) if (this[offset + i].toInt() != value[i].code) return false
  return true
}

internal fun RandomAccessFile.bytesAt(offset: Long, count: Int): ByteArray {
  seek(offset)
  return ByteArray(count).also { readFully(it) }
}

internal fun ByteArray.localDataOffset(offset: Long): Long = offset + ZipEntry.LOCHDR + readUInt16Le(ZipEntry.LOCNAM) + readUInt16Le(ZipEntry.LOCEXT)

internal fun ByteArray.endRecord(): Int? {
  for (i in size - ZipEntry.ENDHDR downTo 0) {
    if (this[i] == 0x50.toByte() && readUInt32Le(i) == ZipEntry.ENDSIG && readUInt16Le(i + ZipEntry.ENDCOM) == size - i - ZipEntry.ENDHDR) return i
  }
  return null
}

internal fun ByteArray.directoryAt(i: Int) = ZipDirectory(readUInt32Le(i + ZipEntry.ENDOFF), readUInt32Le(i + ZipEntry.ENDSIZ), readUInt16Le(i + ZipEntry.ENDTOT))

internal fun ByteArray.zip64Directory(preview: Boolean): ZipDirectory {
  require(size >= ZIP64_END && readUInt32Le(0) == 0x06064b50L)
  val count = readLongLe(32)
  // Only preview budgets the entry count. Offset lookup instead validates the record size.
  if (preview) require(count in 0..Int.MAX_VALUE.toLong()) else require(readLongLe(4) >= 44)
  return ZipDirectory(readLongLe(48), readLongLe(40), count.toInt()).also { require(it.offset >= 0 && it.size >= 0) }
}

internal fun ByteArray.zip64Offset(locator: Int): Long {
  require(locator >= 0 && readUInt32Le(locator) == 0x07064b50L)
  return readLongLe(locator + 8).also { require(it >= 0) }
}

internal fun RandomAccessFile.zipDirectory(): ZipDirectory? {
  val length = length()
  val tailStart = (length - ZIP_TAIL).coerceAtLeast(0)
  val tail = bytesAt(tailStart, (length - tailStart).toInt())
  val i = tail.endRecord() ?: return null
  val directory = tail.directoryAt(i)
  // Either field can independently require ZIP64. Never use a sentinel as a window length.
  if (directory.offset != ZIP32_MAX && directory.size != ZIP32_MAX) return directory
  val locator = tailStart + i - ZIP64_LOCATOR
  if (locator < 0) return null
  return try {
    val record = bytesAt(locator, ZIP64_LOCATOR).zip64Offset(0)
    if (record > locator - ZIP64_END) return null
    bytesAt(record, ZIP64_END).zip64Directory(preview = false)
  } catch (_: IllegalArgumentException) {
    null
  }
}

// A record has three variable-length fields with unsigned 16-bit lengths.
private val directoryWindows = Pools.SynchronizedPool<ByteArray>(4)
private const val MAX_RECORD = ZipEntry.CENHDR + 3 * 0xffff

internal inline fun <T> withDirectoryWindow(block: (ByteArray) -> T): T {
  val bytes = directoryWindows.acquire() ?: ByteArray(MAX_RECORD)
  return try {
    block(bytes)
  } finally {
    directoryWindows.release(bytes)
  }
}

// Returns the record count, or -1 for a partial traversal. Only installed stats require exact completion.
// The caller owns the file and buffer. Each record is borrowed for one callback only.
// A file-backed window may need refilling at the same record after reading its lengths.
internal class ZipDirectory(val offset: Long, val size: Long, val totalEntries: Int) {
  inline fun walk(
    bytes: ByteArray,
    file: RandomAccessFile? = null,
    resync: Boolean = false,
    maxRecords: Int = Int.MAX_VALUE,
    checkCancelled: () -> Unit = {},
    visit: (record: Int, nameStart: Int, nameEnd: Int, extraEnd: Int) -> Unit
  ): Int {
    var pos = 0
    var available = if (file == null) minOf(size, bytes.size.toLong()).toInt() else 0
    var remaining = size
    var count = 0
    var needed = ZipEntry.CENHDR
    while (remaining >= needed && count < maxRecords) {
      if (needed == ZipEntry.CENHDR) checkCancelled()
      if (available - pos < needed) {
        if (file == null || needed > bytes.size) return -1
        file.seek(offset + (size - remaining))
        available = minOf(remaining, bytes.size.toLong()).toInt()
        file.readFully(bytes, 0, available)
        pos = 0
      }
      if (bytes.readUInt32Le(pos) != ZipEntry.CENSIG) {
        if (!resync) return -1
        pos++
        remaining--
        continue
      }
      val start = pos + ZipEntry.CENHDR
      val end = start + bytes.readUInt16Le(pos + ZipEntry.CENNAM)
      val extraEnd = end + bytes.readUInt16Le(pos + ZipEntry.CENEXT)
      val length = extraEnd - pos + bytes.readUInt16Le(pos + ZipEntry.CENCOM)
      if (length > available - pos) {
        needed = length
        continue
      }
      visit(pos, start, end, extraEnd)
      count++
      remaining -= length
      pos += length
      needed = ZipEntry.CENHDR
    }
    return if (remaining == 0L) count else -1
  }
}

// ZIP64 values occur in field order, and only for fields carrying the ZIP32 sentinel.
internal class ZipLocation(bytes: ByteArray, record: Int, extra: Int, end: Int) {
  var size = bytes.readUInt32Le(record + ZipEntry.CENLEN)
    private set
  var compressed = bytes.readUInt32Le(record + ZipEntry.CENSIZ)
    private set
  var offset = bytes.readUInt32Le(record + ZipEntry.CENOFF)
    private set
  var hasOffset = offset != ZIP32_MAX
    private set

  init {
    var i = extra
    while ((!hasOffset || size == ZIP32_MAX || compressed == ZIP32_MAX) && end - i >= 4) {
      val next = i + 4 + bytes.readUInt16Le(i + 2)
      if (next > end) break
      if (bytes.readUInt16Le(i) == 1) {
        var p = i + 4
        if (size == ZIP32_MAX && p + 8 <= next) {
          size = bytes.readLongLe(p)
          p += 8
        }
        if (compressed == ZIP32_MAX && p + 8 <= next) {
          compressed = bytes.readLongLe(p)
          p += 8
        }
        if (!hasOffset && p + 8 <= next) {
          offset = bytes.readLongLe(p)
          hasOffset = true
        }
      }
      i = next
    }
  }
}
