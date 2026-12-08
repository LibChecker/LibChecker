package com.absinthe.libchecker.data.snapshot

import androidx.room3.RoomDatabase
import androidx.room3.useReaderConnection
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.database.backup.OnCompleteListener
import com.absinthe.libchecker.database.backup.RoomBackup
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupRestoreResult
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupRestorer
import java.io.File

class LocalSnapshotDatabaseBackupRestorer(
  private val roomBackup: RoomBackup,
  private val databaseName: String,
  private val database: () -> RoomDatabase
) : SnapshotDatabaseBackupRestorer {

  override suspend fun restore(backupFile: File): SnapshotDatabaseBackupRestoreResult {
    var result: SnapshotDatabaseBackupRestoreResult? = null
    roomBackup
      .database(database(), databaseName)
      .enableLogDebug(true)
      .backupLocation(RoomBackup.BACKUP_FILE_LOCATION_CUSTOM_FILE)
      .backupLocationCustomFile(backupFile)
      .onCompleteListener { success, message, exitCode ->
        result = SnapshotDatabaseBackupRestoreResult(
          success,
          message,
          exitCode,
          requiresRestart = success || exitCode == OnCompleteListener.EXIT_CODE_REOPEN_ORIGINAL_DATABASE
        )
      }
      .restore { staged, version ->
        require(version > 0) { "Missing Room database version" }
        // Force Room to open and migrate the copy before closing the live database.
        val candidate = LCDatabase.openDatabase(staged.name)
        try {
          // A matching Room identity hash can survive a missing table.
          candidate.useReaderConnection { connection ->
            for (table in listOf("item_table", "snapshot_table", "timestamp_table", "track_table", "diff_table", "snapshot_publication")) {
              connection.usePrepared("SELECT 1 FROM $table LIMIT 0") { it.step() }
            }
          }
          // Never restore a derived cache or replay another installation's preference acknowledgement.
          candidate.lcDao().deleteAllSnapshotDiffItems()
          candidate.lcDao().acknowledgePublication()
        } finally {
          candidate.close()
        }
      }
    return checkNotNull(result) { "Database restore did not complete" }
  }
}
