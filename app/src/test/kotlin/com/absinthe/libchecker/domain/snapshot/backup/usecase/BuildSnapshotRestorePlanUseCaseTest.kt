package com.absinthe.libchecker.domain.snapshot.backup.usecase

import java.io.ByteArrayInputStream
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildSnapshotRestorePlanUseCaseTest {

  @Test
  fun databaseExtensionDoesNotRequireOpeningTheDocument() {
    assertEquals(
      SnapshotRestorePlan.DatabaseBackup,
      detectSnapshotRestorePlan("/document/backup.SQLITE3") { error("Unexpected read") }
    )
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
    assertEquals(SnapshotRestorePlan.DatabaseBackup, detectSnapshotRestorePlan("/document/42") { input })
    assertEquals(7, input.available())
    assertTrue(closed)
  }

  @Test
  fun truncatedAndMismatchedHeadersFallBackToArchive() {
    for (content in listOf("", "SQLite format 3", "SQLite format 3X", "SQLite format 2\u0000")) {
      assertEquals(
        SnapshotRestorePlan.ArchiveBackup,
        detectSnapshotRestorePlan(null) { content.byteInputStream() }
      )
    }
  }

  @Test
  fun unavailableDocumentPreservesArchiveFallback() {
    assertEquals(SnapshotRestorePlan.ArchiveBackup, detectSnapshotRestorePlan(null) { null })
    assertEquals(SnapshotRestorePlan.ArchiveBackup, detectSnapshotRestorePlan(null) { throw IOException() })
  }
}
