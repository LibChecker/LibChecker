package com.absinthe.libchecker.utils.dex

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import io.github.libchecker.kapk.Dex
import io.github.libchecker.kapk.DexFileVisit
import io.github.libchecker.kapk.DexView
import io.github.libchecker.kapk.visitFiles
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry
import kotlinx.coroutines.runBlocking

// Full metadata and instruction scans historically accept nested DEX names.
// Streaming class and snapshot scans intentionally consider only root entries.
private val dexSuffix = Regex("""(?<=classes)\d*\.dex$""")

private const val MIN_SPARSE_DEX = 4L * 1024 * 1024

internal fun IZipFile.bufferedDexNames(onEntry: (ZipEntry) -> Unit = {}, checkCancelled: () -> Unit): List<String> = buildList {
  checkCancelled()
  for (entry in getZipEntries()) {
    checkCancelled()
    val name = entry.name
    if (name.contains(".dex") && dexSuffix.containsMatchIn(name)) {
      add(name)
      onEntry(entry)
    }
  }
}

// The caller owns the ZIP. Keep the reservation until all borrowed logical DEX views close.
internal fun IZipFile.visitBufferedDexFiles(
  checkCancelled: () -> Unit,
  shouldStop: () -> Boolean = { false },
  // A metadata traversal always consumes all entries. Statistics can stop on an early hit.
  exhaustive: Boolean = false,
  skipMissing: Boolean = false,
  stringQuery: StoredDexQuery? = null,
  onFailure: (String, Exception) -> Unit,
  onEntryFinished: (Int, Int) -> Unit = { _, _ -> },
  visit: suspend (DexView, Int, Int) -> Unit
) {
  var capacity = 0L
  var fullCapacity = 0L
  var wholeStored = false
  val sparse = stringQuery != null && supportsStoredReads
  var candidates: MutableMap<String, ZipEntry>? = null
  val names = bufferedDexNames({ entry ->
    if (exhaustive && entry.size in 1..MAX_BUFFERED_DEX_BYTES) {
      fullCapacity = maxOf(fullCapacity, entry.size)
      if (sparse && entry.size >= MIN_SPARSE_DEX && entry.method == ZipEntry.STORED &&
        entry.compressedSize == entry.size && entry.crc >= 0
      ) {
        val selected = candidates ?: mutableMapOf<String, ZipEntry>().also { candidates = it }
        selected[entry.name] = entry
      } else {
        capacity = maxOf(capacity, entry.size)
      }
    }
  }, checkCancelled)
  if (names.isEmpty()) return
  if (candidates != null && names.toSet().size != names.size) {
    candidates = null
    capacity = fullCapacity
  }
  // Bridge once per archive on the caller's worker thread. No dispatcher or file ownership change.
  runBlocking {
    sharedDexReadBudget.Workspace().use { workspace ->
      for ((index, name) in names.withIndex()) {
        checkCancelled()
        if (shouldStop()) break
        runCatching {
          val entry = getEntry(name)
          if (entry == null && skipMissing) return@runCatching
          val size = checkNotNull(entry).size
          val match = candidates?.get(name)
          val buffered = if (match != null && entry.name == name && entry.method == match.method &&
            size == match.size && entry.compressedSize == size && entry.crc == match.crc
          ) {
            StoredDexSource(this@visitBufferedDexFiles, entry, workspace, fullCapacity, checkCancelled).use { source ->
              if (source.tryStrings(checkNotNull(stringQuery))) return@runCatching
              // Kotlin annotations often occur in every DEX in an APK. From the first full
              // pass onwards, reserve the largest entry once and avoid further probes.
              capacity = fullCapacity
              wholeStored = true
              candidates = null
              source.buffered
            }
          } else {
            null
          }
          val bytes = buffered ?: readDexEntry(entry, workspace, capacity, checkCancelled, wholeStored)
          // Some packaged DEX files include an opaque trailer. Never expose it to DEX references.
          Dex.visitFiles(bytes, byteCount = size.toInt(), allowTrailingData = true) { view ->
            checkCancelled()
            visit(view, index, names.size)
            if (shouldStop()) DexFileVisit.STOP else DexFileVisit.CONTINUE
          }.getOrThrow()
        }.getOrElseRecoverable { onFailure(name, it) }
        onEntryFinished(index, names.size)
      }
    }
  }
}

internal fun IZipFile.readDexEntry(
  entry: ZipEntry,
  workspace: DexReadBudget.Workspace,
  capacity: Long,
  checkCancelled: () -> Unit,
  wholeStored: Boolean = false
): ByteArray {
  val size = entry.size
  val bytes = workspace.borrow(if (size < 0) size else maxOf(size, capacity), checkCancelled)
  getInputStream(entry).use { input ->
    val block = if (wholeStored && entry.method == ZipEntry.STORED) 256 * 1024 else 64 * 1024
    input.readDexFully(bytes, checkCancelled, end = size.toInt(), blockSize = block)
    checkCancelled()
    if (input.read() != -1) throw IOException("DEX entry exceeds its declared size")
  }
  return bytes
}

internal fun InputStream.readDexFully(
  bytes: ByteArray,
  checkCancelled: () -> Unit,
  start: Int = 0,
  end: Int = bytes.size,
  blockSize: Int = 64 * 1024
) {
  require(start in 0..end && end <= bytes.size)
  var offset = start
  while (offset < end) {
    checkCancelled()
    val block = if (offset == start) DEFAULT_BUFFER_SIZE else blockSize
    val n = read(bytes, offset, minOf(block, end - offset))
    when {
      n < 0 -> throw EOFException("Unexpected end of DEX")

      n > 0 -> offset += n

      else -> {
        val byte = read()
        if (byte < 0) throw EOFException("Unexpected end of DEX")
        bytes[offset++] = byte.toByte()
      }
    }
  }
}
