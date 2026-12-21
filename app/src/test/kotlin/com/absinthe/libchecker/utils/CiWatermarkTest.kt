package com.absinthe.libchecker.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CiWatermarkTest {
  @Test
  fun matchesDecoderFixture() {
    assertEquals(0x4ba01fa2, ciWord(3083))
  }

  @Test
  fun allNonzeroPayloadsDifferFromZeroByAtLeastSevenSectors() {
    val zero = ciWord(0)
    for (version in 1..0xffff) {
      val difference = ciWord(version) xor zero
      assertEquals(version, difference ushr 15)
      assertTrue(difference.countOneBits() >= 7)
    }
  }
}
