package com.absinthe.libchecker.utils.elf

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class ElfLayoutCancellationTest {
  @get:Rule
  val temporaryFolder = TemporaryFolder()

  @Test
  fun pageSizeScanChecksCancellationBetweenProgramHeaders() = runBlocking {
    val bytes = ByteBuffer.allocate(64 + 1000 * 56).order(ByteOrder.LITTLE_ENDIAN)
    bytes.putInt(0, 0x464c457f)
    bytes.put(4, 2).put(5, 1).put(6, 1)
    bytes.putInt(20, 1)
    bytes.putLong(0x20, 64)
    bytes.putShort(0x34, 64)
    bytes.putShort(0x36, 56)
    bytes.putShort(0x38, 1000)
    val file = temporaryFolder.newFile("headers.so").apply { writeBytes(bytes.array()) }
    var checks = 0
    assertFailsWith<CancellationException> {
      file.readElfLayout({ if (++checks == 10) throw CancellationException() })
    }
    assertEquals(10, checks)
  }
}
