package com.absinthe.libchecker.data.snapshot

import androidx.room3.useWriterConnection
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.database.backup.RoomBackup
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupRestoreResult
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupRestorer
import com.absinthe.libchecker.domain.snapshot.backup.repository.StagedSnapshotBackup

class LocalSnapshotDatabaseBackupRestorer(
  private val roomBackup: RoomBackup
) : SnapshotDatabaseBackupRestorer {

  override suspend fun restore(
    backup: StagedSnapshotBackup,
    commit: suspend (replace: suspend () -> Unit) -> Unit
  ): SnapshotDatabaseBackupRestoreResult {
    val result = roomBackup.restoreStaged(backup.file, commit) { staged, version ->
      require(version > 0) { "Missing Room database version" }
      // Check the original identity and migrate first. On the private copy only, remove
      // Room's identity shortcut so reopening runs the generated schema validator.
      val migration = LCDatabase.openDatabase(staged.absolutePath)
      try {
        migration.useWriterConnection { connection ->
          connection.usePrepared("DROP TABLE room_master_table") { it.step() }
        }
      } finally {
        migration.close()
      }
      val candidate = LCDatabase.openDatabase(staged.absolutePath)
      try {
        // Force Room to open and validate its migrated schema before replacing any live rows.
        candidate.useWriterConnection { }
      } finally {
        candidate.close()
      }
    }
    return SnapshotDatabaseBackupRestoreResult(
      result.success,
      result.message,
      result.exitCode
    )
  }
}
