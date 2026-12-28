package com.absinthe.libchecker.domain.snapshot.backup.usecase

import com.absinthe.libchecker.utils.gzipBackup
import com.absinthe.libchecker.utils.stageSnapshotBackup
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class BuildSnapshotRestorePlanUseCaseTest {

  @get:Rule
  val temporary = TemporaryFolder()

  @Test
  fun stagesLegacyAndGzipBackupsWithoutChangingTheirPayload() = runBlocking {
    val archive = byteArrayOf(3, 10, 1, 97)
    val database = "SQLite format 3\u0000".toByteArray() + ByteArray(128 * 1024)
    for ((bytes, plan) in listOf(archive to SnapshotRestorePlan.ArchiveBackup, database to SnapshotRestorePlan.DatabaseBackup)) {
      val packed = ByteArrayOutputStream().apply { gzipBackup().use { it.write(bytes) } }.toByteArray()
      assertContentEquals(bytes, GZIPInputStream(packed.inputStream()).use { it.readBytes() })
      for (input in listOf(bytes, packed)) {
        val file = temporary.newFile()
        input.inputStream().stageSnapshotBackup(file)
        assertEquals(plan, detectSnapshotRestorePlan(file.inputStream()))
        assertContentEquals(bytes, file.readBytes())
      }
    }
  }

  @Test
  fun rejectsCorruptTruncatedAndTrailingDataBeforeRestore() = runBlocking {
    val packed = ByteArrayOutputStream().apply {
      GZIPOutputStream(this).use { it.write(ByteArray(4096)) }
    }.toByteArray()
    val corrupt = packed.clone().apply { this[size - 8] = (this[size - 8].toInt() xor 1).toByte() }
    for (bytes in listOf(corrupt, packed.copyOf(packed.size - 1), packed + 1.toByte())) {
      val result = runCatching { bytes.inputStream().stageSnapshotBackup(temporary.newFile()) }
      assertTrue(result.exceptionOrNull() is IOException)
    }
  }

  @Test
  fun acceptsBoundedOptionalGzipHeaderFields() = runBlocking {
    val payload = ByteArray(4096) { it.toByte() }
    val packed = gzipWithOptionalHeaderField(payload, "file\u0000".toByteArray())
    val file = temporary.newFile()

    packed.inputStream().stageSnapshotBackup(file)

    assertContentEquals(payload, file.readBytes())
  }

  @Test
  fun rejectsOversizedGzipHeaderBeforeReadingTheWholeInput() = runBlocking {
    val payload = ByteArray(4096)
    val hugeName = ByteArray(256 * 1024) { 'a'.code.toByte() } + 0
    val packed = gzipWithOptionalHeaderField(payload, hugeName)
    var bytesRead = 0
    val input = object : ByteArrayInputStream(packed) {
      override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        return super.read(buffer, offset, length).also { bytesRead += it.coerceAtLeast(0) }
      }
    }

    val result = runCatching { input.stageSnapshotBackup(temporary.newFile()) }

    assertTrue(result.exceptionOrNull() is IOException)
    assertTrue(bytesRead < packed.size, message = "Read $bytesRead of ${packed.size} bytes")
  }

  @Test
  fun opaqueDocumentWithFragmentedHeaderReadsOnlyTheHeaderAndCloses() {
    var closed = false
    val input = object : ByteArrayInputStream("SQLite format 3\u0000payload".toByteArray()) {
      override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        return super.read(buffer, offset, minOf(3, length))
      }

      override fun close() {
        closed = true
        super.close()
      }
    }
    assertEquals(SnapshotRestorePlan.DatabaseBackup, detectSnapshotRestorePlan(input))
    assertEquals(7, input.available())
    assertTrue(closed)
  }

  @Test
  fun truncatedAndMismatchedHeadersFallBackToArchive() {
    for (content in listOf("", "SQLite format 3", "SQLite format 3X", "SQLite format 2\u0000")) {
      assertEquals(
        SnapshotRestorePlan.ArchiveBackup,
        detectSnapshotRestorePlan(content.byteInputStream())
      )
    }
  }

  private fun gzipWithOptionalHeaderField(payload: ByteArray, field: ByteArray): ByteArray {
    val packed = ByteArrayOutputStream().apply {
      GZIPOutputStream(this).use { it.write(payload) }
    }.toByteArray()
    packed[3] = 8
    return packed.copyOfRange(0, 10) + field + packed.copyOfRange(10, packed.size)
  }
}
