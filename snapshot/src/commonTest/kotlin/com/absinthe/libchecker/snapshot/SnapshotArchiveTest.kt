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
  fun javaLiteRecordRetainsItsExactBytesOnEveryTarget() {
    // Original app/src/test/resources/json/history.pb, kept inline for Native tests without a class loader.
    val legacy = (
      "d0010a0b636f6d2e6578616d706c6510011a074578616d706c6528ce1730023803480350235a025b5d62025b5d6a025b" +
        "5d72025b5d7a025b5d8201025b5d8a01025b5d980123a00118a80101b201405b7b226e616d65223a22626173652f636c" +
        "61737365732e646578222c2273697a65223a31302c22636c617373436f756e74223a312c226372633332223a317d5db8" +
        "0102c201345b7b226e616d65223a22626173652f7265736f75726365732e61727363222c2273697a65223a34322c2263" +
        "72633332223a327d5dc8012ad00101d80101"
      ).decodeHex()
    val restored = checkNotNull(SnapshotArchive.readRecord(Buffer().write(legacy)))
    assertEquals("com.example", restored.packageName)
    assertEquals(3022L, restored.versionCode)
    assertEquals(true, restored.isArchived)
    assertEquals(42L, restored.resourcesSize)
    val output = Buffer()
    SnapshotArchive.write(restored.message, output)
    assertEquals(legacy, output.readByteString())
  }

  @Test
  fun malformedUtf8LeavesTheFollowingFrameReadable() {
    val input = Buffer().write("030a01ff030a0161".decodeHex())
    assertFailsWith<IOException> { SnapshotArchive.readRecord(input) }
    assertEquals("a", SnapshotArchive.readRecord(input)?.packageName)
    assertNull(SnapshotArchive.readRecord(input))
  }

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
