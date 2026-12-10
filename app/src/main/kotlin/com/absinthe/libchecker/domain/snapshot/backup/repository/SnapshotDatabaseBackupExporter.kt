package com.absinthe.libchecker.domain.snapshot.backup.repository

import android.net.Uri

interface SnapshotDatabaseBackupExporter {

  suspend fun export(destination: Uri): SnapshotDatabaseBackupExportResult
}

data class SnapshotDatabaseBackupExportResult(
  val success: Boolean,
  val message: String,
  val exitCode: Int
)
