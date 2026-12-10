package com.absinthe.libchecker.data.snapshot

import android.net.Uri
import com.absinthe.libchecker.database.backup.RoomBackup
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupExportResult
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupExporter

class LocalSnapshotDatabaseBackupExporter(
  private val roomBackup: RoomBackup
) : SnapshotDatabaseBackupExporter {

  override suspend fun export(destination: Uri): SnapshotDatabaseBackupExportResult {
    val result = roomBackup.backup(destination)
    return SnapshotDatabaseBackupExportResult(result.success, result.message, result.exitCode)
  }
}
