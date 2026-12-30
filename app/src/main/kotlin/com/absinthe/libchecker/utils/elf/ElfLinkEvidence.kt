package com.absinthe.libchecker.utils.elf

import android.system.Os
import java.io.EOFException
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val ELFCLASS32 = 1
private const val ELFCLASS64 = 2
private const val ELFDATA2MSB = 2
private const val DT_NULL = 0L
private const val DT_NEEDED = 1L
private const val SHT_DYNSYM = 11
private const val STB_GLOBAL = 1
private const val STT_FUNC = 2

// The caller owns the file descriptor. All offsets are relative to one verified ZIP entry.
// Header reads share a window; bulk reads never map the APK or copy the entire library.
internal class ElfSlice(
  private val size: Long,
  private val window: ByteBuffer = ByteBuffer.allocate(4096),
  private val transfer: (ByteBuffer, Long) -> Unit
) {
  constructor(fd: FileDescriptor, start: Long, size: Long, window: ByteBuffer) : this(size, window, { buffer, offset ->
    // These buffers are heap-backed. Read directly into them instead of making a
    // temporary direct buffer for every FileChannel positional read on Android.
    while (buffer.hasRemaining()) {
      val count = Os.pread(fd, buffer.array(), buffer.arrayOffset() + buffer.position(), buffer.remaining(), start + offset + buffer.position())
      if (count <= 0) throw EOFException()
      buffer.position(buffer.position() + count)
    }
  }) {
    require(start >= 0 && size >= 0 && start <= Long.MAX_VALUE - size)
  }

  private var base = -1L

  private fun at(offset: Long, count: Int, centered: Boolean = false): Int {
    if (offset < 0 || offset > size - count) throw EOFException()
    if (base < 0 || offset < base || offset - base > window.limit() - count) {
      // DT_NEEDED references often walk backwards through adjacent string-table entries.
      base = if (centered) maxOf(0L, offset - (window.capacity() - count) / 2) else offset
      window.clear()
      window.limit(minOf(size - base, window.capacity().toLong()).toInt())
      transfer(window, base)
      window.flip()
    }
    return (offset - base).toInt()
  }

  fun read(buffer: ByteBuffer, offset: Long) {
    if (offset < 0 || offset > size - buffer.limit()) throw EOFException()
    buffer.rewind()
    if (base >= 0 && offset >= base && offset - base <= window.limit() - buffer.remaining()) {
      buffer.put(window.array(), window.arrayOffset() + (offset - base).toInt(), buffer.remaining())
    } else {
      transfer(buffer, offset)
    }
    buffer.flip()
  }

  fun read(offset: Long, buf: ByteArray, length: Int) = read(ByteBuffer.wrap(buf, 0, length), offset)

  // This view is valid only until another window is loaded. Read the complete ELF
  // header even though only the section directory fields are needed.
  fun header(): ByteBuffer {
    at(0, 6)
    val wide = when (window.get(4).toInt()) {
      ELFCLASS32 -> false
      ELFCLASS64 -> true
      else -> throw IllegalArgumentException("Invalid ELF class")
    }
    at(0, if (wide) 64 else 52)
    require(window.order(ByteOrder.LITTLE_ENDIAN).getInt(0) == 0x464c457f)
    return window.order(if (window.get(5).toInt() == ELFDATA2MSB) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
  }

  fun readString(offset: Long): String {
    if (offset < 0 || offset >= size) throw EOFException()
    val limit = minOf(256L, size - offset).toInt()
    val start = at(offset, limit, centered = true)
    val bytes = window.array()
    for (i in 0 until limit) {
      if (bytes[start + i].toInt() == 0) return String(bytes, start, i, Charsets.ISO_8859_1)
    }
    throw EOFException()
  }
}

internal class ElfLinkEvidence(
  private val source: ElfSlice,
  private val buffers: Buffers = Buffers(),
  private val checkCancelled: () -> Unit
) {
  // One synchronous scan owns these tables. SymbolTable keeps only offsets and sizes.
  class Buffers {
    val sections: ByteBuffer = ByteBuffer.allocate(512 * 64)
    val dynamic: ByteBuffer = ByteBuffer.allocate(1024 * 16)
  }

  private val wide: Boolean
  private val count: Int
  private val sectionSize: Int
  private val sections: ByteBuffer

  init {
    checkCancelled()
    val header = source.header()
    wide = header.get(4).toInt() == ELFCLASS64
    val offset = header.word(if (wide) 40 else 32)
    sectionSize = header.getShort(if (wide) 58 else 46).toInt() and 0xffff
    count = header.getShort(if (wide) 60 else 48).toInt() and 0xffff
    require(count <= 512 && offset >= 0)
    if (count != 0) require(sectionSize == if (wide) 64 else 40)
    checkCancelled()
    sections = buffers.sections.order(header.order())
    sections.clear()
    sections.limit(count * sectionSize)
    source.read(sections, offset)
  }

  // Decode only the fields we use from the section table already read in bulk.
  private fun ByteBuffer.word(at: Int) = if (wide) getLong(at) else getInt(at).toLong() and 0xffffffffL

  private fun section(type: Int): Int? {
    for (i in 0 until count) {
      val at = i * sectionSize
      if (sections.getInt(at + 4) == type) return at
    }
    return null
  }

  private fun offset(at: Int) = sections.word(at + if (wide) 24 else 16)
  private fun size(at: Int) = sections.word(at + if (wide) 32 else 20)
  private fun stride(at: Int) = sections.word(at + if (wide) 56 else 36)

  private fun strings(at: Int): Int {
    val link = sections.getInt(at + if (wide) 40 else 24)
    require(link in 0 until count)
    val table = link * sectionSize
    require(sections.getInt(table + 4) == 3 && offset(table) >= 0 && size(table) >= 0)
    return table
  }

  fun dependencies(): Set<String> {
    checkCancelled()
    val dynamic = checkNotNull(section(6)) { "Missing ELF dynamic section" }
    val table = strings(dynamic)
    val stride = if (wide) 16 else 8
    val length = size(dynamic)
    require(stride(dynamic) == stride.toLong() && length in stride.toLong()..stride * 1024L && length % stride == 0L)
    val entries = buffers.dynamic.order(sections.order())
    entries.clear()
    entries.limit(length.toInt())
    source.read(entries, offset(dynamic))
    val base = offset(table)
    val limit = size(table)
    return buildSet {
      for (i in 0 until entries.limit() step stride) {
        if (i % 512 == 0) checkCancelled()
        val tag = entries.word(i)
        if (tag == DT_NULL) return@buildSet
        if (tag == DT_NEEDED) {
          val index = entries.word(i + stride / 2)
          require(index in 0 until limit)
          val name = source.readString(base + index)
          require(name.length < limit - index)
          add(name)
        }
      }
      error("Unterminated ELF dynamic section")
    }
  }

  fun symbolTable(): SymbolTable? {
    val symbols = section(SHT_DYNSYM) ?: return null
    val table = strings(symbols)
    val stride = if (wide) 24 else 16
    if (size(symbols) !in 1..stride * 4096L || size(table) !in 1..524288L) return null
    require(stride(symbols) == stride.toLong() && size(symbols) % stride == 0L)
    return SymbolTable(offset(symbols), size(symbols).toInt(), offset(table), size(table).toInt(), wide, sections.order())
  }
}

// A descriptor is local to the current scan. It never retains a channel or a library's bytes.
internal class SymbolTable(
  private val address: Long,
  private val length: Int,
  private val strings: Long,
  private val stringBytes: Int,
  private val wide: Boolean,
  private val order: ByteOrder
) {
  // Inspect only externally visible, defined functions. Imports are not evidence of ownership.
  fun signatures(source: ElfSlice, checkCancelled: () -> Unit, library: String, jniOnly: Boolean = false): Set<String> {
    val counts = mutableMapOf<String, Int>()
    var previousPackage: String? = null
    exports(source, checkCancelled, if (jniOnly) null else library.removePrefix("lib").removeSuffix(".so")) { name ->
      if (counts.size < 256) {
        val end = jniPackageEnd(name)
        if (end > 5) {
          // JNI evidence is a set. Repeated methods from a validated or rejected package
          // have no effect on the signature limit or the C/C++ counters.
          val previous = previousPackage
          if (previous != null && previous.length == end && name.startsWith(previous)) return@exports
          previousPackage = name.substring(0, end)
        }
        val key = exportSignature(name, end) ?: return@exports
        counts[key] = (counts[key] ?: 0) + 1
      }
    }
    return counts.filter { (key, count) -> count >= 3 || key.startsWith("jni:") }.keys
  }

  private inline fun exports(source: ElfSlice, checkCancelled: () -> Unit, stem: String?, accept: (String) -> Unit) {
    checkCancelled()
    val stride = if (wide) 24 else 16
    val names = ByteArray(stringBytes)
    source.read(strings, names, names.size)
    // For unrelated filenames the only possible match is a JNI namespace.
    // Avoid reading the symbol table when no such name occurs in its string table.
    // ASCII decodes one character per byte, so ELF offsets remain valid. Use the
    // platform string search for JNI tables instead of a byte loop per method.
    val text = if (stem == null) String(names, Charsets.US_ASCII) else null
    if (text != null && !text.contains("Java_")) return
    val bytes = ByteArray(length)
    source.read(address, bytes, length)
    val entries = ByteBuffer.wrap(bytes).order(order)
    val infoOffset = if (wide) 4 else 12
    var searchTable = text != null
    for (i in 0 until (length / stride)) {
      if (i % 128 == 0) checkCancelled()
      val entry = i * stride
      val info = entry + infoOffset
      val visibility = bytes[info + 1].toInt() and 3
      if (bytes[info].toInt() != (STB_GLOBAL shl 4 or STT_FUNC) ||
        (bytes[info + 2].toInt() == 0 && bytes[info + 3].toInt() == 0) || (visibility != 0 && visibility != 3)
      ) {
        continue
      }
      val start = entries.getInt(entry)
      if (start <= 0 || start > names.size - 6) continue
      // C and C++ evidence must start with the library's own product token.
      // Reject other exports before constructing a String for every symbol in the binary.
      if (stem == null) {
        if (names[start].toInt() != 'J'.code) continue
      } else if (!relevantExport(names, start, stem)) {
        continue
      }
      if (text != null && searchTable) {
        val terminator = text.indexOf('\u0000', start)
        if (terminator - start in 6..192) {
          accept(text.substring(start, terminator))
        } else if (terminator < 0 || terminator - start > 192) {
          // Never repeat an unbounded search in malformed or unusually long tables.
          searchTable = false
        }
        continue
      }
      var end = start
      var ascii = true
      while (end < names.size && end - start < 192 && names[end].toInt() != 0) {
        if (names[end] < 0) ascii = false
        end++
      }
      if (end >= names.size || names[end].toInt() != 0 || end - start < 6) continue
      accept(String(names, start, end - start, if (ascii) Charsets.ISO_8859_1 else Charsets.US_ASCII))
    }
  }

  private fun relevantExport(names: ByteArray, start: Int, stem: String): Boolean {
    val first = names[start].toInt().toChar()
    if (first == 'J' && names[start + 1].toInt().toChar() == 'a') return true
    if (stem.length < 5) return false
    var pos = start
    if (first == '_') {
      if (names[pos + 1].toInt().toChar() != 'Z' || names[pos + 2].toInt().toChar() != 'N') return false
      pos += 3
      if (names[pos].toInt().toChar() == 'K') pos++
      while (pos < names.size && names[pos].toInt() in 48..57) pos++
    }
    if (pos > names.size - 5) return false
    val width = if (first == '_' && stem[3] == '_') 4 else 5
    if ((0 until width).all { names[pos + it].toInt().toChar().equals(stem[it], true) }) return true
    // A prefixed adapter may re-export the long C API named by its suffix.
    if (first == '_' || stem.length <= 7 || !first.isLetter()) return false
    var n = 0
    while (n < stem.length && pos + n < names.size) {
      val c = names[pos + n].toInt()
      if (c == 0) return false
      if (c == 95) break
      n++
    }
    return n in 7 until stem.length && pos + n < names.size &&
      (0 until n).all { names[pos + it].toInt().toChar().equals(stem[stem.length - n + it], true) }
  }
}

// Only use complete delimited identifiers. Escaped JNI names are skipped rather than
// splitting an escaped underscore or mistaking a type suffix for a package segment.
private fun jniPackageEnd(name: String): Int {
  if (!name.startsWith("Java_")) return -1
  // A JNI escape belongs to its identifier. Only unescaped separators delimit
  // package/class/method, and the overload signature begins after a double separator.
  var method = 0
  var end = 0
  var separator = name.indexOf('_', 5)
  while (separator >= 0) {
    val next = name.getOrNull(separator + 1)
    // A leading escaped underscore or Unicode character in an identifier also
    // produces two underscores. Neither digit can start an overload descriptor.
    if (next == '_' && name.getOrNull(separator + 2) != '1' && name.getOrNull(separator + 2) != '0') break
    if (next == null || next !in '0'..'3') {
      end = method
      method = separator
    }
    separator = name.indexOf('_', separator + 1)
  }
  return end
}

private fun jniSignature(name: String, end: Int): String? {
  var start = 5
  var parts = 0
  while (start < end) {
    val separator = name.indexOf('_', start)
    if (separator - start < 2 || name[start].isDigit()) return null
    parts++
    start = separator + 1
  }
  return if (parts >= 3) "jni:" + name.substring(5, end) else null
}

internal fun exportSignature(name: String, packageEnd: Int = jniPackageEnd(name)): String? {
  if (packageEnd >= 0) return jniSignature(name, packageEnd)
  if (name.startsWith("_ZN")) {
    // Outermost length-prefixed namespace of an Itanium nested name.
    val start = if (name.startsWith("_ZNK")) 4 else 3
    var end = start
    while (end < name.length && name[end] in '0'..'9') end++
    val n = name.substring(start, end).toIntOrNull() ?: return null
    if (n !in 5..64 || end + n >= name.length) return null
    val root = name.substring(end, end + n)
    return if (root.first().isLetter()) "cpp:$root" else null
  }
  val prefix = name.substringBefore('_', "")
  return if (prefix.length in 5..48 && prefix.first().isLetter()) "api:$prefix" else null
}
