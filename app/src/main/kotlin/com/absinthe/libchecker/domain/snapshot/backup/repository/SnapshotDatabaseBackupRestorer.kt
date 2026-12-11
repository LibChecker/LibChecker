package com.absinthe.libchecker.domain.snapshot.backup.repository

import java.io.File

/** Only the privately owned input may be migrated in place during the staging callback. */
class StagedSnapshotBackup internal constructor(val file: File)

interface SnapshotDatabaseBackupRestorer {

  // Validate the private input first, then submit only the live transaction for coordinated publication.
  suspend fun restore(
    backup: StagedSnapshotBackup,
    commit: suspend (replace: suspend () -> Unit) -> Unit
  ): SnapshotDatabaseBackupRestoreResult
}

data class SnapshotDatabaseBackupRestoreResult(
  val success: Boolean,
  val message: String,
  val exitCode: Int
)
