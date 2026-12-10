package com.absinthe.libchecker.domain.snapshot.backup.usecase

import android.net.Uri
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupExportResult
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupExporter

class CreateSnapshotDatabaseBackupUseCase(
  private val databaseBackupExporter: SnapshotDatabaseBackupExporter
) {

  suspend operator fun invoke(destination: Uri): SnapshotDatabaseBackupExportResult {
    return databaseBackupExporter.export(destination)
  }
}
