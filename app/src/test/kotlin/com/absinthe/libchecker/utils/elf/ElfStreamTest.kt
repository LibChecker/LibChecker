package com.absinthe.libchecker.utils.elf

import io.github.libchecker.kapk.Elf
import io.github.libchecker.kapk.ParseResult
import io.github.libchecker.kapk.layoutEvidence
import io.github.libchecker.kapk.withDetails
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class ElfStreamTest {
  @get:Rule
  val directory = TemporaryFolder()

  @Test
  fun readsOnlyEnoughOfLargeStreamForRequestedOffset() = runBlocking {
    val bytes = library(8 * 1024 * 1024, 5000)
    val input = CountingInputStream(bytes.inputStream())
    val result = input.use { Elf.layoutEvidence(it, bytes.size.toLong()) }
    assertEquals(16384L, result.getOrThrow().minDeclaredLoadAlignment)
    assertTrue(input.bytesRead <= 8192)
  }

  @Test
  fun rejectsTruncatedAndUnknownLengthWithoutPublishingAlignment() = runBlocking {
    val bytes = library(4096, 64)
    bytes.copyOf(3).inputStream().use {
      assertTrue(Elf.layoutEvidence(it, bytes.size.toLong()) is ParseResult.Failure)
    }
    val input = CountingInputStream(bytes.inputStream())
    input.use { assertTrue(Elf.layoutEvidence(it, -1L) is ParseResult.Failure) }
    assertEquals(0, input.bytesRead)
  }

  @Test
  fun rejectsDistantOffsetWithoutRequestingOneHugeRead() = runBlocking {
    val input = GuardedInputStream(library(4096, 4 * 1024 * 1024).inputStream(), 4096)
    input.use {
      assertTrue(Elf.layoutEvidence(it, 8L * 1024 * 1024) is ParseResult.Failure)
    }
    assertTrue(input.maxRequestedLength <= 4096)
  }

  @Test
  fun cancellationStopsDistantReadWithinOneCopyBlock() = runBlocking {
    val bytes = library(1024 * 1024, 900000)
    val input = CountingInputStream(bytes.inputStream())
    assertFailsWith<CancellationException> {
      input.use {
        Elf.layoutEvidence(it, bytes.size.toLong()) {
          if (input.bytesRead >= 12 * 1024) throw CancellationException()
        }
      }
    }
    assertTrue(input.bytesRead in 12288..16384)
  }

  @Test
  fun cancellationDuringSpillClosesInputAndRemovesTemporaryFile() = runBlocking {
    val bytes = library(2 * 1024 * 1024, 64)
    var closed = false
    val input = object : ByteArrayInputStream(bytes) {
      override fun close() {
        closed = true
        super.close()
      }
    }
    assertFailsWith<CancellationException> {
      input.use {
        Elf.withDetails(
          it,
          size = bytes.size.toLong(),
          temporaryDirectory = directory.root,
          checkCancelled = { if (input.available() < bytes.size - 4096) throw CancellationException() }
        ) { view -> view.layoutEvidence() }
      }
    }
    assertTrue(closed)
    assertTrue(directory.root.listFiles()!!.isEmpty())
  }

  @Test
  fun spillsLargeStreamPastInMemoryLimitAndSupportsBackwardReads() = runBlocking {
    val bytes = library(1024 * 1024 + 16384, 1024 * 1024 + 12345)
    val result = bytes.inputStream().use { input ->
      Elf.withDetails(input, temporaryDirectory = directory.root) { view ->
        assertEquals(1, directory.root.listFiles()!!.size)
        val first = view.layoutEvidence()
        assertEquals(first, view.layoutEvidence())
        first
      }
    }
    assertEquals(16384L, result.getOrThrow().minDeclaredLoadAlignment)
    assertTrue(directory.root.listFiles()!!.isEmpty())
  }

  private fun library(size: Int, program: Int): ByteArray {
    val bytes = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    bytes.putInt(0, 0x464c457f).put(4, 2).put(5, 1).put(6, 1)
    bytes.putShort(16, 3).putInt(20, 1).putLong(32, program.toLong())
    bytes.putShort(52, 64).putShort(54, 56).putShort(56, 1)
    if (program <= size - 56) bytes.putInt(program, 1).putLong(program + 48, 16384)
    return bytes.array()
  }

  private class CountingInputStream(
    input: InputStream
  ) : FilterInputStream(input) {
    var bytesRead: Int = 0
      private set

    override fun read(): Int {
      return super.read().also {
        if (it >= 0) {
          bytesRead++
        }
      }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
      return super.read(buffer, offset, length).also {
        if (it > 0) {
          bytesRead += it
        }
      }
    }
  }

  private class GuardedInputStream(
    input: InputStream,
    private val maxBulkReadLength: Int
  ) : FilterInputStream(input) {
    var maxRequestedLength: Int = 0
      private set

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
      maxRequestedLength = maxOf(maxRequestedLength, length)
      if (length > maxBulkReadLength) {
        throw AssertionError("Attempted a $length-byte bulk read")
      }
      return super.read(buffer, offset, length)
    }
  }
}
