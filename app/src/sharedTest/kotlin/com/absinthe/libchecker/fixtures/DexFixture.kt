package com.absinthe.libchecker.fixtures

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.Adler32
import okio.Buffer

internal data class TestClass(
  val descriptor: String,
  val parent: String = "Ljava/lang/Object;",
  val strings: List<String> = emptyList(),
  val metadata: List<Int>? = null
)

internal fun classDex(descriptor: String) = testDex(listOf(TestClass(descriptor)))

// Generate only the tables used by class, string and Kotlin metadata tests. Instruction tests
// use compiler-generated code separately so they can exercise real method and code items.
internal fun testDex(classes: List<TestClass> = emptyList(), strings: List<String> = emptyList()): ByteArray {
  val definitions = classes.sortedBy { it.descriptor }
  val annotated = definitions.filter { it.metadata != null }
  val annotation = "Lkotlin/Metadata;"
  val types = buildSet {
    definitions.forEach {
      add(it.descriptor)
      add(it.parent)
    }
    if (annotated.isNotEmpty()) add(annotation)
  }.sorted()
  val pool = buildSet {
    addAll(types)
    addAll(strings)
    definitions.forEach { addAll(it.strings) }
    if (annotated.isNotEmpty()) add("mv")
  }.sorted()
  val header = 112
  val stringIds = header
  val typeIds = stringIds + pool.size * 4
  val classDefs = typeIds + types.size * 4
  val dataStart = classDefs + definitions.size * 32
  val data = Buffer()
  fun position() = dataStart + data.size.toInt()
  fun align() {
    while (data.size % 4L != 0L) data.writeByte(0)
  }

  val offsets = pool.map { text ->
    val offset = position()
    data.uleb(text.length)
    for (c in text) {
      val n = c.code
      when {
        n in 1..127 -> data.writeByte(n)
        n < 2048 -> data.writeByte(192 or (n shr 6)).writeByte(128 or (n and 63))
        else -> data.writeByte(224 or (n shr 12)).writeByte(128 or ((n shr 6) and 63)).writeByte(128 or (n and 63))
      }
    }
    data.writeByte(0)
    offset
  }
  val items = annotated.associate { type ->
    val offset = position()
    val version = checkNotNull(type.metadata)
    data.writeByte(1)
    data.uleb(types.binarySearch(annotation))
    data.uleb(1)
    data.uleb(pool.binarySearch("mv"))
    data.writeByte(0x1c)
    data.uleb(version.size)
    for (value in version) data.writeByte(0x64).writeIntLe(value)
    type.descriptor to offset
  }
  align()
  val sets = items.mapValues { (_, offset) ->
    position().also { data.writeIntLe(1).writeIntLe(offset) }
  }
  val directories = sets.mapValues { (_, offset) ->
    position().also { data.writeIntLe(offset).writeIntLe(0).writeLongLe(0) }
  }
  val map = position()
  val sections = Buffer()
  fun section(kind: Int, count: Int, offset: Int) {
    if (count > 0) sections.writeIntLe(kind).writeIntLe(count).writeIntLe(offset)
  }
  section(0, 1, 0)
  section(1, pool.size, stringIds)
  section(2, types.size, typeIds)
  section(6, definitions.size, classDefs)
  section(0x2002, pool.size, dataStart)
  if (items.isNotEmpty()) {
    section(0x2004, items.size, items.values.first())
    section(0x1003, sets.size, sets.values.first())
    section(0x2006, directories.size, directories.values.first())
  }
  section(0x1000, 1, map)
  data.writeIntLe((sections.size / 12).toInt()).writeAll(sections)

  val bytes = ByteArray(position())
  val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
  buf.put("dex\n035\u0000".toByteArray())
  buf.position(32)
  buf.putInt(bytes.size).putInt(header).putInt(0x12345678)
  buf.putInt(52, map)
  fun table(at: Int, count: Int, offset: Int) {
    if (count != 0) buf.putInt(at, count).putInt(at + 4, offset)
  }
  table(56, pool.size, stringIds)
  table(64, types.size, typeIds)
  table(96, definitions.size, classDefs)
  table(104, data.size.toInt(), dataStart)
  buf.position(header)
  offsets.forEach { buf.putInt(it) }
  types.forEach { buf.putInt(pool.binarySearch(it)) }
  for (type in definitions) {
    buf.putInt(types.binarySearch(type.descriptor)).putInt(1).putInt(types.binarySearch(type.parent))
    buf.putInt(0).putInt(-1).putInt(directories[type.descriptor] ?: 0).putLong(0)
  }
  buf.put(data.readByteArray())
  val digest = MessageDigest.getInstance("SHA-1")
  digest.update(bytes, 32, bytes.size - 32)
  digest.digest().copyInto(bytes, 12)
  buf.putInt(8, Adler32().apply { update(bytes, 12, bytes.size - 12) }.value.toInt())
  return bytes
}

internal fun Buffer.uleb(value: Int) {
  var n = value
  while (n >= 128) {
    writeByte((n and 127) or 128)
    n = n ushr 7
  }
  writeByte(n)
}
