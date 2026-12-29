package com.absinthe.libchecker.domain.app.detail.insight

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class UnityFsArchiveTest {
  @Test
  fun readsTheRequestedPrefixAndReportsTheOriginalEntrySize() {
    for (method in listOf(0, 2, 3)) {
      for (tail in listOf(false, true)) {
        for (reopen in listOf(false, true)) {
          val member = ByteArray(256) { it.toByte() }
          val bundle = archive(method, tail, member)
          for (limit in listOf(1, 17, 128, 512)) {
            val result = requireNotNull(read(bundle, "member.bin", limit, reopen))
            assertContentEquals(member.copyOf(minOf(member.size, limit)), result.bytes)
            assertEquals(member.size.toLong(), result.size)
          }
          assertNull(read(bundle, "missing", 32, reopen))
          assertNull(read(bundle.copyOf(bundle.size - 1), "member.bin", 32, reopen))
          assertNull(read(bundle, "member.bin", 513, reopen))
        }
      }
    }
  }

  @Test
  fun streamsLargeTailPayloadWithAndWithoutReopening() {
    val member = ByteArray(1_900_000).also { Random(0x131415).nextBytes(it) }
    for (method in listOf(0, 3)) {
      val bundle = archive(method, true, member)
      for (reopen in listOf(false, true)) {
        val result = requireNotNull(read(bundle, "member.bin", 512, reopen))
        assertContentEquals(member.copyOf(512), result.bytes)
        assertEquals(member.size.toLong(), result.size)
      }
    }
  }

  @Test
  fun readsOverlappingMatchesAndRejectsInvalidDistanceBeyondRequestedPrefix() {
    val member = ByteArray(49) { 65 }
    // One A, a 26-byte overlapping match and five final literals.
    val block = byteArrayOf(0x1f, 65, 1, 0, 7, 0x50, 65, 65, 65, 65, 65)
    val bundle = archive(3, false, member, block)
    assertContentEquals(member, read(bundle, "member.bin", 49)?.bytes)
    block[2] = 0
    assertNull(read(archive(3, false, member, block), "member.bin", 18))
  }

  @Test
  fun validatesTailAfterPrefixAndReadsAcrossHistoryWrap() {
    val data = ByteArray(70000) { it.toByte() }
    val result = read(archive(2, false, data, skip = 65536), "member.bin", 512)
    assertContentEquals(data.copyOfRange(65536, 66048), result?.bytes)
    val badTail = byteArrayOf(0x40, 1, 2, 3, 4, 0, 0, 0x50, 1, 2, 3, 4, 5)
    assertNull(read(archive(2, false, ByteArray(30), badTail), "member.bin", 18))
  }

  private fun read(bytes: ByteArray, entry: String, limit: Int, reopen: Boolean = false) = UnityFsArchive.readEntryPrefix(
    bytes.inputStream(),
    bytes.size.toLong(),
    entry,
    limit,
    if (reopen) ({ bytes.inputStream() }) else null
  )

  private fun archive(
    method: Int,
    tail: Boolean,
    member: ByteArray,
    lastBlock: ByteArray? = null,
    skip: Int = 0
  ): ByteArray {
    val blocks = listOf(ByteArray(12), ByteArray(7) + member.copyOf(17), member.copyOfRange(17, member.size))
    fun pack(data: ByteArray): ByteArray {
      if (method == 0) return data
      val out = ByteArrayOutputStream()
      // One literal-only LZ4 sequence, independent of the production decoder.
      out.write(minOf(15, data.size) shl 4)
      var extra = data.size - 15
      while (extra >= 255) {
        out.write(255)
        extra -= 255
      }
      if (extra >= 0) out.write(extra)
      out.write(data)
      return out.toByteArray()
    }
    val packed = blocks.map { if (it === blocks.last() && lastBlock != null) lastBlock else pack(it) }
    val info = ByteArrayOutputStream()
    DataOutputStream(info).use { out ->
      out.write(ByteArray(16))
      out.writeInt(blocks.size)
      blocks.forEachIndexed { index, bytes ->
        out.writeInt(bytes.size)
        out.writeInt(packed[index].size)
        out.writeShort(method)
      }
      out.writeInt(1)
      out.writeLong(19L + skip)
      out.writeLong(member.size.toLong() - skip)
      out.writeInt(4)
      out.writeBytes("member.bin\u0000")
    }
    val directory = pack(info.toByteArray())
    val buf = ByteArrayOutputStream()
    DataOutputStream(buf).use { out ->
      out.writeBytes("UnityFS\u0000")
      out.writeInt(8)
      out.writeBytes("5.x.x\u00006000.0.1f1\u0000")
      out.writeLong(0)
      out.writeInt(directory.size)
      out.writeInt(info.size())
      out.writeInt(0x240 or method or if (tail) 0x80 else 0)
      while (buf.size() % 16 != 0) out.writeByte(0)
      if (!tail) out.write(directory)
      while (buf.size() % 16 != 0) out.writeByte(0)
      packed.forEach(out::write)
      if (tail) out.write(directory)
    }
    return buf.toByteArray().also { ByteBuffer.wrap(it).putLong(29, it.size.toLong()) }
  }
}
