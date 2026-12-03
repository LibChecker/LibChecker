package com.absinthe.libchecker.utils.manifest

import java.nio.ByteBuffer
import java.nio.ByteOrder

// The AXML visitor trusts chunk strides and eagerly materializes every string and style span.
internal fun validateBinaryXml(bytes: ByteArray) {
  val data = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
  fun u16(at: Int) = data.getShort(at).toInt() and 0xffff
  require(bytes.size >= 8 && u16(0) == 3)
  val end = data.getInt(4)
  var p = u16(2)
  require(end in 8..bytes.size && p in 8..end)
  var depth = 0
  var sawPool = false
  while (p < end) {
    require(end - p >= 8)
    val type = u16(p)
    val header = u16(p + 2)
    val size = data.getInt(p + 4)
    require(header >= 8 && size in header..end - p)
    when (type) {
      1 -> {
        require(!sawPool && header >= 28)
        sawPool = true
        val count = data.getInt(p + 8)
        val styleCount = data.getInt(p + 12)
        val utf8 = data.getInt(p + 16) and 0x100 != 0
        val stringsAt = data.getInt(p + 20)
        val stylesAt = data.getInt(p + 24)
        require(count in 0..131072 && styleCount in 0..count)
        require(stringsAt in header + 4 * (count + styleCount)..size)
        val stringsEnd = if (styleCount == 0) size else stylesAt.also { require(it in stringsAt..size) }
        var decoded = 0L
        for (i in 0 until count) {
          val offset = data.getInt(p + header + 4 * i)
          require(offset in 0 until stringsEnd - stringsAt)
          val start = p + stringsAt + offset
          var pos = start
          if (utf8) {
            repeat(2) { pos += if (data[pos] < 0) 2 else 1 }
            while (pos < p + stringsEnd && data[pos].toInt() != 0) pos++
            require(pos < p + stringsEnd)
          } else {
            val short = u16(pos)
            val length = if (short < 0x8000) short else ((short and 0x7fff) shl 16) or u16(pos + 2)
            pos += if (short < 0x8000) 2 else 4
            require(pos <= p + stringsEnd && length in 0..(p + stringsEnd - pos) / 2)
            pos += length * 2
          }
          decoded += pos - start
          require(decoded <= 24L * 1024 * 1024)
        }
        var spans = 0
        for (i in 0 until styleCount) {
          val offset = data.getInt(p + header + (count + i) * 4)
          // The visitor also attempts a span lookup for a NO_ENTRY (-1) slot.
          require(offset == -1 || offset in 0..size - stylesAt - 4)
          var pos = p + stylesAt + offset
          require(pos <= p + size - 4)
          while (data.getInt(pos) in 0 until count) {
            require(p + size - pos >= 16 && ++spans <= 131072)
            pos += 12
          }
        }
      }

      0x102 -> {
        require(size - header >= 20 && ++depth <= 256)
        val attributes = p + header
        val offset = u16(attributes + 8)
        val stride = u16(attributes + 10)
        val count = u16(attributes + 12)
        require(offset in 20..size - header && stride >= 20 && count <= (size - header - offset) / stride)
      }

      0x103 -> require(depth-- > 0)
    }
    p += size
  }
  require(sawPool && depth == 0)
}
