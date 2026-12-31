package com.absinthe.libchecker.utils.apk

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ApkVersionCodeJvmTest {
  @Test fun matchesLegacyLongDecodeForSignedOctalDecimalHexAndMalformedValues() {
    for (text in listOf("0", "08", "-010", "0x10", "+#FF", "-0X8000000000000000", "0xFFFFFFFF", "-1", "4294967296", "1_0", "0x+1", "++1", "0x", "", " 5", "9223372036854775808")) {
      val expected = runCatching { java.lang.Long.decode(text) }.getOrNull()
      val fields = mapOf("versionCode" to text, "versionCodeMajor" to "3")
      if (expected == null) {
        assertFailsWith<NumberFormatException>(text) { fields.apkVersionCode() }
      } else {
        assertEquals((3L shl 32) or (expected and 0xffffffffL), fields.apkVersionCode(), text)
      }
    }
  }
}
