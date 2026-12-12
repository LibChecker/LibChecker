package com.absinthe.libchecker.data.snapshot

import androidx.room3.useReaderConnection
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseFileRepository

class LocalSnapshotDatabaseFileRepository(private val database: LCDatabase) : SnapshotDatabaseFileRepository {

  // Measure the logical main database including committed WAL pages without forcing a checkpoint.
  override suspend fun getDatabaseSizeBytes(): Long = database.useReaderConnection { connection ->
    connection.usePrepared("SELECT page_count * page_size FROM pragma_page_count, pragma_page_size") { statement ->
      check(statement.step())
      statement.getLong(0)
    }
  }
}
