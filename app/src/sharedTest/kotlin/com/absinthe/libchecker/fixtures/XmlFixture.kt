package com.absinthe.libchecker.fixtures

import android.util.TypedValue
import okio.Buffer

/** Minimal binary XML for tests that vary attribute order, namespaces and malformed values. */
internal data class XmlValue(val type: Int, val data: Int, val text: String? = null) {
  companion object {
    fun text(text: String) = XmlValue(TypedValue.TYPE_STRING, 0, text)
    fun reference(id: Int) = XmlValue(TypedValue.TYPE_REFERENCE, id)
    fun number(n: Int) = XmlValue(TypedValue.TYPE_INT_DEC, n)
    fun flag(enabled: Boolean) = XmlValue(TypedValue.TYPE_INT_BOOLEAN, if (enabled) -1 else 0)
    fun float(n: Float) = XmlValue(TypedValue.TYPE_FLOAT, n.toRawBits())
  }
}

internal class XmlTag(private val namespace: String?, private val name: String) {
  private class Attribute(val ns: String?, val name: String, val id: Int, val raw: String?, val value: XmlValue)
  private val attributes = mutableListOf<Attribute>()
  private val children = mutableListOf<XmlTag>()

  fun child(ns: String?, name: String) = XmlTag(ns, name).also(children::add)

  fun attr(ns: String?, name: String, id: Int, raw: String?, value: XmlValue) {
    attributes += Attribute(ns, name, id, raw, value)
  }

  fun writeTo(out: Buffer, string: (String?, Int) -> Int) {
    val ns = string(namespace, 0)
    val tag = string(name, 0)
    out.node(0x102, 36 + 20 * attributes.size, ns, tag)
    out.writeShortLe(20).writeShortLe(20).writeShortLe(attributes.size).writeShortLe(0).writeIntLe(0)
    for (a in attributes) {
      out.writeIntLe(string(a.ns, 0)).writeIntLe(string(a.name, a.id.coerceAtLeast(0))).writeIntLe(string(a.raw, 0))
      out.writeShortLe(8).writeByte(0).writeByte(a.value.type)
      out.writeIntLe(a.value.text?.let { string(it, 0) } ?: a.value.data)
    }
    children.forEach { it.writeTo(out, string) }
    out.node(0x103, 24, ns, tag)
  }
}

private fun Buffer.node(type: Int, length: Int, first: Int, second: Int) {
  writeShortLe(type).writeShortLe(16).writeIntLe(length).writeIntLe(1).writeIntLe(-1)
  writeIntLe(first).writeIntLe(second)
}

internal class XmlFixture {
  private val roots = mutableListOf<XmlTag>()
  private val namespaces = mutableListOf<Pair<String, String>>()

  fun child(ns: String?, name: String) = XmlTag(ns, name).also(roots::add)

  fun namespace(prefix: String, uri: String) {
    namespaces += prefix to uri
  }

  fun toByteArray(): ByteArray {
    // Include the resource ID in the key so tests can simulate conflicting framework IDs.
    val indices = linkedMapOf<Pair<String, Int>, Int>()
    fun string(text: String?, id: Int): Int = if (text == null) -1 else indices.getOrPut(text to id) { indices.size }
    val events = Buffer()
    for ((prefix, uri) in namespaces) events.node(0x100, 24, string(prefix, 0), string(uri, 0))
    roots.forEach { it.writeTo(events, ::string) }
    for ((prefix, uri) in namespaces.asReversed()) events.node(0x101, 24, string(prefix, 0), string(uri, 0))

    val offsets = Buffer()
    val strings = Buffer()
    val ids = Buffer()
    for ((text, id) in indices.keys) {
      require(text.length < 32768)
      ids.writeIntLe(id)
      offsets.writeIntLe(strings.size.toInt())
      strings.writeShortLe(text.length)
      text.forEach { strings.writeShortLe(it.code) }
      strings.writeShortLe(0)
    }
    while (strings.size % 4 != 0L) strings.writeByte(0)
    val start = 28 + 4 * indices.size
    val poolSize = start + strings.size.toInt()
    val mapSize = 8 + ids.size.toInt()
    return Buffer().apply {
      writeShortLe(3).writeShortLe(8).writeIntLe(8 + poolSize + mapSize + events.size.toInt())
      writeShortLe(1).writeShortLe(28).writeIntLe(poolSize).writeIntLe(indices.size)
      writeIntLe(0).writeIntLe(0).writeIntLe(start).writeIntLe(0)
      writeAll(offsets)
      writeAll(strings)
      writeShortLe(0x180).writeShortLe(8).writeIntLe(mapSize)
      writeAll(ids)
      writeAll(events)
    }.readByteArray()
  }
}
