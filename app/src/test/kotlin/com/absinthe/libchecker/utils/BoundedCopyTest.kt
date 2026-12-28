package com.absinthe.libchecker.utils

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import okio.Buffer

class BoundedCopyTest {
  @Test
  fun overflowDoesNotWriteOrConsumeBeyondTheProbe() {
    val bytes = ByteArray(20_000) { it.toByte() }
    val source = Buffer().write(bytes)
    val sink = Buffer()
    assertFailsWith<IllegalStateException> {
      source.copyToLimited(sink, 8193) { error("too large") }
    }
    assertContentEquals(bytes.copyOf(8193), sink.readByteArray())
    assertContentEquals(bytes.copyOfRange(8194, bytes.size), source.readByteArray())
  }

  @Test
  fun shortReadsAndExactLimitsPreserveAllBytes() {
    val bytes = ByteArray(20_000) { it.toByte() }
    for (limit in listOf(bytes.size.toLong(), Long.MAX_VALUE)) {
      val source = Buffer().write(bytes)
      val sink = Buffer()
      assertEquals(bytes.size.toLong(), source.copyToLimited(sink, limit) { error("unexpected overflow") })
      assertContentEquals(bytes, sink.readByteArray())
    }
  }
}
