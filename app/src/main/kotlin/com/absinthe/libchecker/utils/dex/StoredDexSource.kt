package com.absinthe.libchecker.utils.dex

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import io.github.libchecker.kapk.Dex
import io.github.libchecker.kapk.DexStringView
import io.github.libchecker.kapk.RandomAccessSource
import io.github.libchecker.kapk.openStrings
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipEntry

// A descriptor is only a prefilter. Its presence requires the ordinary full DEX visitor.
internal class StoredDexQuery(val fullIfPresent: String?, val visit: (suspend (DexStringView) -> Unit)?)

// The ZIP owns the file. Keep a cursor on its uncompressed entry, reopening only on backward
// seeks. The small window normally covers both a string length and the following MUTF-8 prefix.
internal class StoredDexSource(
  private val zip: IZipFile,
  private val entry: ZipEntry,
  private val workspace: DexReadBudget.Workspace,
  private val capacity: Long,
  private val checkCancelled: () -> Unit
) : RandomAccessSource,
  AutoCloseable {
  override val size = entry.size
  private var stream: InputStream? = null
  private var position = 0L
  private var start = -1L
  private val window = ByteArray(256)

  var buffered: ByteArray? = null
    private set
  private var windows = 0

  suspend fun tryStrings(query: StoredDexQuery): Boolean {
    val view = runCatching {
      checkExtent()
      Dex.openStrings(this).getOrThrow()
    }.getOrElseRecoverable { return false }
    view.use {
      if (it.header.version == 41) return false
      val key = query.fullIfPresent
      if (key == null) {
        checkNotNull(query.visit).invoke(it)
      } else {
        val hit = it.findString(key)
        if (!hit.isComplete || hit.valueOrNull() != null) return false
        val visit = query.visit ?: return true
        // Keep the real queries in their original order and on the same string budget.
        Dex.openStrings(this).getOrThrow().use { strings ->
          visit(strings)
          check(strings.findString(key).getOrThrow() == null)
        }
      }
      return true
    }
  }

  // Probe the last byte and EOF before any callback. Range reads do not establish a CRC.
  private fun checkExtent() {
    val input = seek(size - 1)
    if (input.read() < 0 || input.read() != -1) throw IOException("Unexpected stored DEX length")
    close()
  }

  override suspend fun readAt(offset: Long, count: Int): ByteArray {
    checkCancelled()
    require(offset >= 0 && count >= 0 && offset <= size - count)
    if (start >= 0 && offset >= start && offset + count <= position) {
      val from = (offset - start).toInt()
      return window.copyOfRange(from, from + count)
    }
    val bytes = buffered ?: run {
      if (++windows <= 128) {
        try {
          return load(offset, count)
        } catch (_: IOException) {
          // A stream can stop supporting skip after the initial probe.
        }
      }
      // Continue this same view from one budgeted full read. Never replay a visitor.
      close()
      zip.readDexEntry(entry, workspace, capacity, checkCancelled).also { buffered = it }
    }
    return bytes.copyOfRange(offset.toInt(), offset.toInt() + count)
  }

  private fun load(offset: Long, count: Int): ByteArray {
    val input = seek(offset)
    start = -1
    if (count > window.size) {
      val data = ByteArray(count)
      input.readDexFully(data, checkCancelled)
      position += count
      return data
    }
    val n = minOf(window.size.toLong(), size - offset).toInt()
    input.readDexFully(window, checkCancelled, end = n)
    start = offset
    position += n
    return window.copyOf(count)
  }

  private fun seek(offset: Long): InputStream {
    if (offset < position) close()
    val input = stream ?: zip.getInputStream(entry).also { stream = it }
    var attempts = 0
    while (position < offset) {
      checkCancelled()
      if (++attempts > 32) throw IOException("Too many short skips")
      val n = input.skip(offset - position)
      if (n <= 0 || n > offset - position) throw IOException("Cannot skip stored DEX bytes")
      position += n
    }
    return input
  }

  override fun close() {
    stream?.close()
    stream = null
    start = -1
    position = 0
  }
}
