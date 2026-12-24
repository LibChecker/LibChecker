package com.absinthe.libchecker.utils.apk.locale

import com.absinthe.libchecker.compat.IZipFile
import java.io.Closeable
import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.util.zip.ZipEntry

// A type's offset table and its values are interleaved reads. Keep both in the
// working set, along with recently used string-pool pages. Never mmap APK paths.
internal class ResourceTableInput private constructor(
  val size: Int,
  private val open: (() -> InputStream)?,
  private val checkCancelled: () -> Unit
) : Closeable {
  private val pages = arrayOfNulls<ByteBuffer>((size + MASK) ushr SHIFT)
  private val slots = IntArray(WINDOWS) { -1 }
  private var next = 0
  private var stream: InputStream? = null
  private var position = 0
  private var rewinds = 0
  private var endChecked = open == null

  constructor(bytes: ByteArray) : this(bytes.size, null, {}) {
    useArray(bytes)
  }

  private constructor(zip: IZipFile, entry: ZipEntry, checkCancelled: () -> Unit) :
    this(entry.size.toInt(), { zip.getInputStream(entry) }, checkCancelled)

  private fun useArray(bytes: ByteArray) {
    for (index in pages.indices) {
      val start = index shl SHIFT
      pages[index] = ByteBuffer.wrap(bytes, start, minOf(PAGE, size - start)).slice().order(ByteOrder.LITTLE_ENDIAN)
    }
  }

  private fun page(p: Int): ByteBuffer {
    val index = p ushr SHIFT
    return pages[index] ?: load(index)
  }

  private fun load(index: Int): ByteBuffer {
    checkCancelled()
    val start = index shl SHIFT
    if (start < position) {
      close()
      position = 0
      // Avoid repeated seeks on unordered tables. Continue the current parser
      // on a dense copy so callbacks already delivered are never replayed.
      if (++rewinds > WINDOWS) {
        val bytes = requireNotNull(open)().use { it.readSized(size, checkCancelled) }
        useArray(bytes)
        endChecked = true
        return requireNotNull(pages[index])
      }
    }
    val input = stream ?: requireNotNull(open)().also { stream = it }
    while (position < start) {
      checkCancelled()
      val skipped = input.skip(minOf(PAGE, start - position).toLong())
      if (skipped <= 0) {
        if (input.read() < 0) throw EOFException()
        position++
      } else {
        position += skipped.toInt()
      }
    }
    val previous = slots[next]
    val buffer = if (previous < 0) {
      ByteBuffer.allocate(PAGE).order(ByteOrder.LITTLE_ENDIAN)
    } else {
      requireNotNull(pages[previous]).also { pages[previous] = null }
    }
    val end = minOf(size, start + PAGE)
    while (position < end) {
      checkCancelled()
      val count = input.read(buffer.array(), position - start, end - position)
      if (count <= 0) throw EOFException()
      position += count
    }
    if (position == size) {
      require(input.read() == -1)
      endChecked = true
    }
    buffer.limit(end - start)
    slots[next] = index
    next = (next + 1) % WINDOWS
    pages[index] = buffer
    return buffer
  }

  // A skipped chunk can extend to the end of the entry. Its declaration alone
  // does not prove that the whole entry was present.
  fun verifyEnd() {
    if (!endChecked) page(size - 1)
  }

  fun u8(p: Int) = page(p).get(p and MASK).toInt() and 255

  fun u16(p: Int): Int {
    val offset = p and MASK
    if (offset == MASK) return u8(p) or (u8(p + 1) shl 8)
    return page(p).getShort(offset).toInt() and 0xffff
  }

  fun int(p: Int): Int {
    val offset = p and MASK
    if (offset > PAGE - 4) return u16(p) or (u16(p + 2) shl 16)
    return page(p).getInt(offset)
  }

  fun string(p: Int, length: Int, charset: Charset): String {
    require(length in 0..PAGE && p in 0..size - length)
    if (length == 0) return ""
    val offset = p and MASK
    val buffer = page(p)
    if (offset + length <= PAGE) return String(buffer.array(), buffer.arrayOffset() + offset, length, charset)
    // Resource names and language declarations are limited to 16 KiB.
    val copy = ByteArray(length)
    buffer.array().copyInto(copy, 0, buffer.arrayOffset() + offset, buffer.arrayOffset() + PAGE)
    val tail = page(p + PAGE - offset)
    tail.array().copyInto(copy, PAGE - offset, tail.arrayOffset(), tail.arrayOffset() + length - (PAGE - offset))
    return String(copy, charset)
  }

  override fun close() {
    stream?.close()
    stream = null
  }

  companion object {
    private const val SHIFT = 16
    private const val PAGE = 1 shl SHIFT
    private const val MASK = PAGE - 1
    private const val WINDOWS = 8

    fun open(zip: IZipFile, entry: ZipEntry, checkCancelled: () -> Unit): ResourceTableInput = if (entry.method == ZipEntry.STORED && entry.size > WINDOWS * PAGE) {
      ResourceTableInput(zip, entry, checkCancelled)
    } else {
      ResourceTableInput(zip.getInputStream(entry).use { it.readSized(entry.size.toInt(), checkCancelled) })
    }
  }
}

internal fun InputStream.readSized(size: Int, checkCancelled: () -> Unit): ByteArray {
  val bytes = ByteArray(size)
  var offset = 0
  while (offset < size) {
    checkCancelled()
    val count = read(bytes, offset, minOf(size - offset, 65536))
    if (count <= 0) throw EOFException()
    offset += count
  }
  require(read() == -1)
  return bytes
}
