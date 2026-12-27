package com.absinthe.libchecker.utils.dex

import com.absinthe.libchecker.compat.IZipFile
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BufferedDexReaderTest {
  private class Archive(size: Long, val payload: ByteArray = ByteArray(0)) : IZipFile {
    val entry = ZipEntry("classes.dex").apply { if (size >= 0) this.size = size }
    var opened = 0
    var lookups = 0
    var consumed = 0
    var streamClosed = false
    var archiveClosed = false
    override fun getZipEntries() = Collections.enumeration(listOf(entry))
    override fun getEntry(name: String) = entry.also { lookups++ }
    override fun getInputStream(entry: ZipEntry): ByteArrayInputStream {
      opened++
      return object : ByteArrayInputStream(payload) {
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = super.read(buffer, offset, length).also { if (it > 0) consumed += it }
        override fun close() {
          streamClosed = true
          super.close()
        }
      }
    }
    override fun close() {
      archiveClosed = true
    }
  }

  @Test
  fun cancellationStopsAtBlockBoundaryAndOnlyOwnerClosesArchive() {
    for (owned in listOf(false, true)) {
      val archive = Archive(65536, ByteArray(65536))
      fun scan() = archive.visitBufferedDexFiles(
        checkCancelled = { if (archive.consumed >= 8192) throw CancellationException() },
        onFailure = { _, error -> throw AssertionError(error) }
      ) { _, _, _ -> error("Cancelled entry reached visitor") }
      assertThrows(CancellationException::class.java) {
        if (owned) archive.use { scan() } else scan()
      }
      assertEquals(8192, archive.consumed)
      assertEquals(1, archive.lookups)
      assertTrue(archive.streamClosed)
      assertEquals(owned, archive.archiveClosed)
    }
  }

  @Test
  fun borrowedArchiveRejectsOversizedOrUnknownDexBeforeOpeningInput() {
    for (size in listOf(-1L, MAX_BUFFERED_DEX_BYTES + 1)) {
      val archive = Archive(size)
      assertThrows(IOException::class.java) {
        archive.visitBufferedDexFiles({}, onFailure = { _, error -> throw error }) { _, _, _ -> error("Unexpected DEX") }
      }
      assertEquals(0, archive.opened)
      assertFalse(archive.archiveClosed)
    }
  }

  @Test
  fun declaredSizeMismatchClosesInputAndReportsIncompleteRead() {
    for (size in listOf(7L, 9L)) {
      val archive = Archive(size, ByteArray(8))
      val failures = mutableListOf<Exception>()
      archive.visitBufferedDexFiles({}, onFailure = { _, error -> failures.add(error) }) { _, _, _ -> error("Unexpected DEX") }
      assertTrue(failures.single() is IOException)
      assertTrue(archive.streamClosed)
      assertFalse(archive.archiveClosed)
    }
  }

  @Test
  fun zeroLengthReadMakesProgressWithoutReplacingTheHeaderPrefix() {
    val data = byteArrayOf(1, 2, 3, 4)
    val input = object : ByteArrayInputStream(data) {
      override fun read(buffer: ByteArray, offset: Int, length: Int) = 0
    }
    val target = byteArrayOf(42, 0, 0, 0, 0)
    input.readDexFully(target, {}, start = 1)
    assertArrayEquals(byteArrayOf(42, 1, 2, 3, 4), target)
  }
}
