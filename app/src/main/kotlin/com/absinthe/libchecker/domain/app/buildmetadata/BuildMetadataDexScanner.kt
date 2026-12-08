package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.utils.dex.ZipDexContainer2
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.dexbacked.raw.HeaderItem
import com.android.tools.smali.dexlib2.util.DexUtil
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.zip.Adler32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import kotlinx.coroutines.CancellationException
import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.buffer
import okio.source

internal const val MAX_BUILD_METADATA_DEX_BYTES = 64L * 1024 * 1024
private val dexBudget = DexReadBudget(minOf(Runtime.getRuntime().maxMemory() / 8, MAX_BUILD_METADATA_DEX_BYTES).toInt())
private const val DIRECT_READ_BYTES = 1024L * 1024
private const val WINDOW_BYTES = 32L * 1024
internal const val KOTLIN_METADATA_ANNOTATION = "Lkotlin/Metadata;"
internal const val R8_MARKER_PREFIX = "~~R8{"
private val idTableItemSizes = intArrayOf(4, 4, 12, 8, 8, 32) // string, type, proto, field, method, class
private val kotlinMarker = KOTLIN_METADATA_ANNOTATION.encodeUtf8()
private val r8Marker = R8_MARKER_PREFIX.encodeUtf8()

// Reserve the whole entry atomically. A supported DEX larger than the shared
// budget can still be read, but must run alone. Visitors borrow the DEX only.
internal class DexReadBudget(private val capacity: Int) {
  private val bytes = Semaphore(capacity, true)

  fun withEntry(size: Long, checkCancelled: () -> Unit, read: () -> Unit) {
    if (size !in 0..MAX_BUILD_METADATA_DEX_BYTES) throw IOException("Unsupported DEX size: $size")
    val weight = size.coerceIn(1L, capacity.toLong()).toInt()
    runCatching {
      while (!bytes.tryAcquire(weight, 50, TimeUnit.MILLISECONDS)) checkCancelled()
    }.getOrElse { interrupted ->
      if (interrupted !is InterruptedException) throw interrupted
      Thread.currentThread().interrupt()
      throw CancellationException("Interrupted waiting for DEX memory", interrupted)
    }
    try {
      checkCancelled()
      read()
    } finally {
      bytes.release(weight)
    }
  }
}

internal fun visitBuildMetadataDexFiles(
  apk: File,
  zip: IZipFile,
  readKotlin: Boolean,
  readR8: Boolean,
  checkCancelled: () -> Unit,
  onReadFailure: () -> Unit,
  visit: (DexBackedDexFile) -> Unit
): Boolean {
  val markers = listOfNotNull(kotlinMarker.takeIf { readKotlin }, r8Marker.takeIf { readR8 })
  val container = ZipDexContainer2(apk, Opcodes.getDefault(), zip, MAX_BUILD_METADATA_DEX_BYTES, checkCancelled)
  var complete = true
  runCatching {
    for (name in container.dexEntryNames) {
      checkCancelled()
      runCatching {
        val entry = zip.getEntry(name) ?: continue
        if (entry.size in (DIRECT_READ_BYTES + 1)..MAX_BUILD_METADATA_DEX_BYTES &&
          !zip.mayContainMetadata(entry, markers, checkCancelled)
        ) {
          continue
        }
        dexBudget.withEntry(entry.size, checkCancelled) {
          container.getEntry(name)?.dexFile?.let(visit)
        }
      }.getOrElseRecoverable { e ->
        complete = false
        onReadFailure()
      }
    }
  }.getOrElseRecoverable { e ->
    complete = false
    onReadFailure()
  }
  return complete
}

/** A negative probe avoids allocating the whole DEX. A hit always goes through dexlib. */
private fun IZipFile.mayContainMetadata(entry: ZipEntry, markers: List<ByteString>, checkCancelled: () -> Unit): Boolean {
  DataInputStream(getInputStream(entry)).use { input ->
    val header = ByteArray(HeaderItem.ITEM_SIZE)
    input.readFully(header)
    val version = DexUtil.verifyDexHeader(header, 0)
    val fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
    // Container DEX and nonstandard layouts retain the full reader's validation.
    if (version >= 41 || fields.getInt(HeaderItem.HEADER_SIZE_OFFSET) != header.size ||
      fields.getInt(HeaderItem.FILE_SIZE_OFFSET).toLong() != entry.size || !fields.hasValidTables(entry.size)
    ) {
      return true
    }

    val checksum = Adler32().apply {
      update(header, HeaderItem.CHECKSUM_DATA_START_OFFSET, header.size - HeaderItem.CHECKSUM_DATA_START_OFFSET)
    }
    val overlap = markers.maxOf { it.size } - 1L
    val mapOffset = fields.getInt(HeaderItem.MAP_OFFSET).toLong()
    val source = CheckedInputStream(input, checksum).source().buffer()
    try {
      source.buffer.write(header)
      var remaining = entry.size
      while (remaining > 0) {
        checkCancelled()
        val count = minOf(remaining, WINDOW_BYTES)
        if (!source.request(count)) throw EOFException("Truncated DEX entry")
        val mapInWindow = mapOffset - (entry.size - remaining)
        if (mapInWindow in 0..(count - 4)) {
          val mapSize = source.peek().use { peek ->
            peek.skip(mapInWindow)
            peek.readIntLe()
          }
          if (mapSize < 0 || mapOffset + 4L + mapSize * 12L > entry.size) return true
        }
        // Query the bounded in-memory window. Searching the BufferedSource would buffer the whole entry.
        if (markers.any { source.buffer.indexOf(it) >= 0 }) return true
        val consumed = if (count == remaining) count else count - overlap
        source.skip(consumed)
        remaining -= consumed
      }
      if (!source.exhausted()) throw IOException("DEX entry exceeds its declared size")
    } finally {
      // The outer input owns the ZIP stream; return any unread window segments to Okio.
      source.buffer.clear()
    }
    return checksum.value.toInt() != fields.getInt(HeaderItem.CHECKSUM_OFFSET)
  }
}

private fun ByteBuffer.hasValidTables(size: Long): Boolean {
  val mapOffset = getInt(HeaderItem.MAP_OFFSET)
  if (mapOffset < HeaderItem.ITEM_SIZE || mapOffset % 4 != 0 || mapOffset + 4L > size) return false
  for ((index, width) in idTableItemSizes.withIndex()) {
    val field = HeaderItem.STRING_COUNT_OFFSET + index * 8
    val count = getInt(field)
    val offset = getInt(field + 4)
    if (count == 0 && offset == 0) continue
    val end = offset + count.toLong() * width
    if (count <= 0 || offset < HeaderItem.ITEM_SIZE || offset % 4 != 0 || end > size) return false
  }
  return true
}
