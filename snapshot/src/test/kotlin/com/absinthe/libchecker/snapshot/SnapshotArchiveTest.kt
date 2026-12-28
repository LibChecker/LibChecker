package com.absinthe.libchecker.snapshot

import com.absinthe.libchecker.protocol.Snapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import okio.Buffer
import okio.ByteString.Companion.decodeHex
import okio.IOException

class SnapshotArchiveTest {
  @Test
  fun consumesExactlyOneFrameAndPreservesUnknownFields() {
    // packageName="a", unknown field 28=7, then an empty record.
    val input = Buffer().write("060a0161e0010700".decodeHex())
    val first = checkNotNull(SnapshotArchive.read(input))
    assertEquals("a", first.packageName)
    assertEquals("e00107".decodeHex(), first.unknownFields)
    assertEquals(Snapshot(), SnapshotArchive.read(input))
    assertNull(SnapshotArchive.read(input))
    val output = Buffer()
    SnapshotArchive.write(first, output)
    assertEquals("060a0161e00107".decodeHex(), output.readByteString())
  }

  @Test
  fun preservesUnsignedBitPatternsAndLargeIntegers() {
    val original = Snapshot(packageName = "应用", timeStamp = Long.MAX_VALUE, abi = -1, targetApi = 65535)
    val buffer = Buffer()
    SnapshotArchive.write(original, buffer)
    assertEquals(original, SnapshotArchive.read(buffer))
  }

  @Test
  fun rejectsBadLengthsBeforeReadingTheNextRecord() {
    val input = Buffer().write("030a016100".decodeHex())
    assertFailsWith<IllegalArgumentException> { SnapshotArchive.read(input, maxBytes = 2) }
    assertEquals(4L, input.size)
    for (hex in listOf("80", "80808080808080808080", "030a01", "020a01", "030a01ff")) {
      assertFailsWith<IOException>(hex) { SnapshotArchive.read(Buffer().write(hex.decodeHex())) }
    }
  }
}
