package com.absinthe.libchecker.domain.app.detail.insight

import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightDefinition.Check
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightDefinition.Layout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BinaryHeaderReaderTest {
  @Test
  fun resolvesCheckedOffsetsAndUnsignedFieldWidths() {
    val bytes = ByteArray(128)
    bytes.fill(-1, 0, 4)
    byteArrayOf(1, 0x23, 0x45, 0x67, 0x89.toByte()).copyInto(bytes, 7)
    bytes[13] = 0xfe.toByte()
    val value = "123.4.56b7"
    value.encodeToByteArray().copyInto(bytes, 16)
    byteArrayOf(0x80.toByte(), 0x7f).copyInto(bytes, 16 + value.length + 1)
    val checks = listOf(
      Check("u32be@0", "eq", "4294967295"),
      Check("u64be@4", "eq", "4886718345"),
      Check("u8@13", "eq", "254"),
      Check("u32le@end", "eq", "32640"),
      Check("end+4", "le", "size"),
      Check("size", "ge", "u8@13+1")
    )
    val layout = Layout(16, checks)
    assertEquals(value, BinaryHeaderReader.read(bytes, 300, listOf(layout), listOf("#.#.#[ab]#")))
    bytes[4] = 0x80.toByte()
    assertNull(BinaryHeaderReader.read(bytes, 300, listOf(layout), listOf("#.#.#[ab]#")))
  }

  @Test
  fun disallowsOverflowTruncatedCapturesAndConflictingLayouts() {
    fun checked(check: Check) = Layout(0, listOf(check))
    val bytes = "1\u00002\u0000".encodeToByteArray()
    val valid = checked(Check("end", "eq", "2"))
    val mask = listOf("#")
    assertNull(BinaryHeaderReader.read(bytes, 4, listOf(checked(Check("size+9223372036854775807", "ge", "0"))), mask))
    assertNull(BinaryHeaderReader.read(bytes, 4, listOf(checked(Check("u32be@end", "eq", "0"))), mask))
    assertNull(BinaryHeaderReader.read(bytes, 4, listOf(valid, Layout(2, listOf(Check("end", "eq", "4")))), mask))
    assertNull(BinaryHeaderReader.read(bytes, 3, listOf(valid), mask))
    assertNull(BinaryHeaderReader.read("1".repeat(128).encodeToByteArray(), 1000, listOf(valid), mask))
    val bounded = checked(Check("end", "le", "size"))
    val exact = ("1".repeat(128) + "\u0000").encodeToByteArray()
    assertEquals("1".repeat(128), BinaryHeaderReader.read(exact, 129, listOf(bounded), mask))
    assertNull(BinaryHeaderReader.read(("1".repeat(129) + "\u0000").encodeToByteArray(), 130, listOf(bounded), mask))
  }

  @Test
  fun masksMatchWholeAsciiValuesIncludingAmbiguousDigitRuns() {
    val layout = Layout(0, listOf(Check("end", "eq", "size")))
    fun read(value: String, mask: String): String? {
      val bytes = (value + "\u0000").encodeToByteArray()
      return BinaryHeaderReader.read(bytes, bytes.size.toLong(), listOf(layout), listOf(mask))
    }
    assertEquals("1219b", read("1219b", "#1#[ab]"))
    assertNull(read("12", "#1#"))
    assertNull(read("12β", "#[ab]"))
    assertNull(read("12]", "#[ab]"))
    assertNull(read("x12", "#"))
    assertNull(read("12x", "#"))
    assertTrue(BinaryHeaderReader.validFormat("a._-9#"))
    val ascii = "word with spaces!?\u0000".encodeToByteArray()
    assertEquals("word with spaces!?", BinaryHeaderReader.read(ascii, ascii.size.toLong(), listOf(layout), emptyList()))
    listOf("", "##", "[", "[]", "[a1]", "[a-z]", "#+", "a".repeat(81)).forEach {
      assertFalse(BinaryHeaderReader.validFormat(it), message = it)
    }
  }

  @Test
  fun rejectsNonAsciiEvenWhenTheEncodingIsValidUtf8AndNoMaskIsRequired() {
    val layout = Layout(1, listOf(Check("end", "eq", "size")))
    val bytes = "x1.2β\u0000".encodeToByteArray()
    assertNull(BinaryHeaderReader.read(bytes, bytes.size.toLong(), listOf(layout), emptyList()))
  }

  @Test
  fun rejectsUnsupportedExpressionsAndInvalidBounds() {
    for (term in listOf("", "-1", "9223372036854775808", "u64le@0", "u8@512", "1++2", "1+2+3", "u8@-1", "size ")) {
      assertFalse(BinaryHeaderReader.validLayout(Layout(0, listOf(Check(term, "eq", "0")))), message = term)
    }
    assertFalse(BinaryHeaderReader.validLayout(Layout(512, listOf(Check("0", "eq", "0")))))
    assertFalse(BinaryHeaderReader.validLayout(Layout(511, listOf(Check("0", "lt", "1")))))
    assertFalse(BinaryHeaderReader.validLayout(Layout(0, emptyList())))
    assertTrue(BinaryHeaderReader.validLayout(Layout(511, listOf(Check("u8@511", "le", "9223372036854775807")))))
  }
}
