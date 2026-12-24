package com.absinthe.libchecker.utils.apk.locale

import java.util.BitSet
import java.util.Locale

/** Reads configuration/entry presence, not resolved strings (which would include Android fallback). */
internal object LocaleResourceTable {
  data class ResourceType(val packageName: String, val typeId: Int)

  data class Table(
    val locales: Set<String>,
    val stringKeys: Map<String, Map<ResourceType, BitSet>>,
    val xml: LocaleConfigIndex = LocaleConfigIndex()
  )

  fun read(bytes: ByteArray, xmlOwner: String?, checkCancelled: () -> Unit = {}): Table = read(ResourceTableInput(bytes), xmlOwner, checkCancelled)

  fun read(bytes: ResourceTableInput, xmlOwner: String?, checkCancelled: () -> Unit): Table = Reader(bytes, xmlOwner, checkCancelled).read()

  // Read only values explicitly referenced by a locale declaration, never the translated corpus.
  fun readStringValues(
    bytes: ByteArray,
    ids: Set<Int>,
    checkCancelled: () -> Unit,
    onValue: (id: Int, text: String?, alias: Int?) -> Unit
  ) = readStringValues(ResourceTableInput(bytes), ids, checkCancelled, onValue)

  fun readStringValues(
    bytes: ResourceTableInput,
    ids: Set<Int>,
    checkCancelled: () -> Unit,
    onValue: (id: Int, text: String?, alias: Int?) -> Unit
  ) = Reader(bytes, null, checkCancelled).readStringValues(ids, onValue)

  private data class Chunk(val type: Int, val start: Int, val body: Int, val end: Int) {
    fun at(offset: Int, length: Int): Int {
      require(offset >= 0 && length >= 0 && offset <= end - start - length)
      return start + offset
    }
  }

  private class Reader(val bytes: ResourceTableInput, val xmlOwner: String?, val checkCancelled: () -> Unit) {
    private val locales = mutableSetOf<String>()
    private val keys = mutableMapOf<String, MutableMap<ResourceType, BitSet>>()
    private val xml = LocaleConfigIndex()
    private var groups = 0
    private var globalStrings: Chunk? = null

    private fun u8(p: Int) = bytes.u8(p)
    private fun u16(p: Int) = bytes.u16(p)
    private fun int(p: Int) = bytes.int(p)

    private fun chunk(p: Int, limit: Int): Chunk {
      require(p in 0..limit - 8)
      val header = u16(p + 2)
      val size = int(p + 4)
      require(header in 8..size && size <= limit - p)
      return Chunk(u16(p), p, p + header, p + size)
    }

    private inline fun Chunk.forChildren(action: (Chunk) -> Unit) {
      var p = body
      while (p < end) {
        checkCancelled()
        val child = chunk(p, end)
        action(child)
        p = child.end
      }
    }

    fun read(): Table {
      visitTypes(::readType)
      return Table(locales, keys, xml)
    }

    fun readStringValues(ids: Set<Int>, onValue: (Int, String?, Int?) -> Unit) {
      val wanted = ids.groupBy({ it ushr 16 }, { it and 0xffff })
      visitTypes { type, pkgId, key, typeName ->
        val prefix = (pkgId shl 8) or key.typeId
        val entries = wanted[prefix]
        if (typeName == "string" && entries != null) {
          visitEntries(type, entries) { entryId, valueType, value ->
            val id = (prefix shl 16) or entryId
            val text = if (valueType == 3) {
              runCatching {
                poolString(requireNotNull(globalStrings), value, maxChars = 255)
              }.getOrElse { failure ->
                if (failure !is IllegalArgumentException) throw failure
                null
              }
            } else {
              null
            }
            onValue(id, text, value.takeIf { valueType == 1 && it != 0 })
          }
        }
      }
    }

    private fun visitTypes(visit: (Chunk, Int, ResourceType, String) -> Unit) {
      val root = chunk(0, bytes.size)
      require(root.type == 2 && root.body >= 12 && root.end == bytes.size)
      var packages = 0
      root.forChildren { child ->
        when (child.type) {
          1 -> if (globalStrings == null) globalStrings = child

          0x0200 -> {
            readPackage(child, visit)
            packages++
          }
        }
      }
      require(packages == int(8))
      bytes.verifyEnd()
    }

    private fun readPackage(pkg: Chunk, visit: (Chunk, Int, ResourceType, String) -> Unit) {
      val p = pkg.start
      require(pkg.body - p >= 284)
      val id = int(p + 8)
      require(id in 0..255)
      val name = bytes.string(p + 12, 256, Charsets.UTF_16LE).substringBefore('\u0000')
      val typeOffset = if (pkg.body - p >= 288) int(p + 284) else 0
      require(typeOffset in 0..254)
      val typeStrings = chunk(pkg.at(int(p + 268), 8), pkg.end)
      require(typeStrings.type == 1)
      val names = mutableMapOf<Int, String>()
      pkg.forChildren { type ->
        if (type.type != 0x0201) return@forChildren
        require(type.body - type.start >= 24)
        val rawId = u8(type.start + 8)
        require(rawId in 1..255 - typeOffset)
        val typeName = names.getOrPut(rawId) { poolString(typeStrings, rawId - 1) }
        visit(type, id, ResourceType(name, rawId + typeOffset), typeName)
      }
    }

    private fun readType(type: Chunk, pkgId: Int, key: ResourceType, typeName: String) {
      val tag = locale(type.start + 20, type.body)
      val owner = xmlOwner
      var bits: BitSet? = null
      var present = false
      visitEntries(type) { entryId, valueType, valueData ->
        if (owner != null && typeName == "xml" && !xml.truncated) {
          val id = (pkgId shl 24) or (key.typeId shl 16) or entryId
          val target = when (valueType) {
            1 -> LocaleConfigIndex.Reference(valueData)

            3 -> runCatching {
              LocaleConfigIndex.File(owner, poolString(requireNotNull(globalStrings), valueData))
            }.getOrElse { failure ->
              if (failure !is IllegalArgumentException) throw failure
              LocaleConfigIndex.Unknown
            }

            else -> LocaleConfigIndex.Unknown
          }
          xml.add(id, target)
        }
        // @null has no value; an explicitly empty string or reference still has a locale entry.
        if (valueData == 0 && valueType in 0..1) return@visitEntries
        present = true
        if (typeName == "string" && valueType >= 0) {
          val index = bits ?: keys.getOrPut(tag) { mutableMapOf() }.getOrPut(key) {
            require(++groups <= 2048) // Bound the number of bitsets that can grow to a high sparse ID.
            BitSet()
          }.also { bits = it }
          index.set(entryId)
        }
      }
      if (present && tag.isNotEmpty() && locales.add(tag)) require(locales.size <= 2048)
    }

    private inline fun visitEntries(type: Chunk, wanted: List<Int>? = null, visit: (Int, Int, Int) -> Unit) {
      val p = type.start
      val flags = u8(p + 9)
      require(flags in 0..2)
      val count = int(p + 12)
      val entries = type.at(int(p + 16), 0)
      val stride = if (flags == 2) 2 else 4
      require(count in 0..65536 && entries - type.body >= count * stride)
      var previousId = -1
      for (n in 0 until (wanted?.size ?: count)) {
        if (n and 1023 == 0) checkCancelled()
        val i = when {
          wanted == null -> n
          flags == 1 -> sparseIndex(type.body, count, wanted[n])
          else -> wanted[n]
        }
        if (i !in 0 until count) continue
        val at = type.body + i * stride
        val entryId = if (flags == 1) u16(at) else i
        require(wanted != null || entryId > previousId)
        previousId = entryId
        val offset = when (flags) {
          1 -> u16(at + 2) * 4
          2 -> u16(at).let { if (it == 0xffff) -1 else it * 4 }
          else -> int(at)
        }
        if (offset == -1) continue
        require(offset in 0..type.end - entries - 8)
        val entry = entries + offset
        val entryFlags = u16(entry + 2)
        val valueType: Int
        val valueData: Int
        if (entryFlags and 8 != 0) {
          require(entryFlags and 1 == 0)
          valueType = entryFlags ushr 8
          valueData = int(entry + 4)
        } else {
          val size = u16(entry)
          if (entryFlags and 1 != 0) {
            require(size in 16..type.end - entry && int(entry + 12) in 0..(type.end - entry - size) / 12)
            visit(entryId, -1, 0)
            continue
          }
          require(size in 8..type.end - entry - 8)
          val value = entry + size
          require(u16(value) in 8..type.end - value)
          valueType = u8(value + 3)
          valueData = int(value + 4)
        }
        visit(entryId, valueType, valueData)
      }
    }

    private fun sparseIndex(start: Int, count: Int, wanted: Int): Int {
      var lo = 0
      var hi = count - 1
      while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val id = u16(start + mid * 4)
        if (id == wanted) return mid
        if (id < wanted) lo = mid + 1 else hi = mid - 1
      }
      return -1
    }

    private fun locale(p: Int, limit: Int): String {
      val size = int(p)
      require(size in 12..limit - p)
      val language = unpack(p + 8, 'a')
      if (language.isEmpty()) return ""
      val region = unpack(p + 10, '0')
      fun field(offset: Int, length: Int): String = if (offset + length <= size) {
        bytes.string(p + offset, length, Charsets.US_ASCII).substringBefore('\u0000')
      } else {
        ""
      }
      val script = if (size <= 52 || u8(p + 52) == 0) field(36, 4) else ""
      val variant = field(40, 8).lowercase(Locale.ROOT)
      val numbering = field(53, 8)
      val locale = Locale.Builder().setLanguage(language).setRegion(region).setScript(script).setVariant(variant)
      if (numbering.isNotEmpty()) locale.setUnicodeLocaleKeyword("nu", numbering)
      return locale.build().toLanguageTag()
    }

    private fun unpack(p: Int, base: Char): String {
      val a = u8(p)
      val b = u8(p + 1)
      if (a == 0) return ""
      if (a and 128 == 0) return bytes.string(p, 2, Charsets.US_ASCII)
      return charArrayOf(base + (b and 31), base + ((b ushr 5) or ((a and 3) shl 3)), base + ((a ushr 2) and 31)).concatToString()
    }

    private fun poolString(pool: Chunk, index: Int, maxChars: Int = 4096): String {
      val p = pool.start
      require(pool.body - p >= 28)
      val count = int(p + 8)
      val strings = pool.at(int(p + 20), 0)
      require(count in 0..(strings - pool.body) / 4 && index in 0 until count)
      val offset = int(pool.body + index * 4)
      val styles = int(p + 24)
      val end = if (styles == 0) pool.end else pool.at(styles, 0)
      require(offset in 0 until end - strings)
      var pos = strings + offset
      val utf8 = int(p + 16) and 0x100 != 0
      fun nextLength(): Int {
        val width = if (utf8) 1 else 2
        require(pos <= end - width)
        val first = if (utf8) u8(pos) else u16(pos)
        pos += width
        val marker = if (utf8) 0x80 else 0x8000
        if (first < marker) return first
        require(pos <= end - width)
        val second = if (utf8) u8(pos) else u16(pos)
        pos += width
        return ((first - marker) shl (width * 8)) or second
      }
      val chars = nextLength()
      require(chars in 0..maxChars)
      val length = if (utf8) nextLength() else chars * 2
      require(length <= maxChars * 4 && length <= end - pos - (if (utf8) 1 else 2))
      return bytes.string(pos, length, if (utf8) Charsets.UTF_8 else Charsets.UTF_16LE)
    }
  }
}
