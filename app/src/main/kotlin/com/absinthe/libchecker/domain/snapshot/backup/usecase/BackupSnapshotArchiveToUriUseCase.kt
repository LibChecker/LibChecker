package com.absinthe.libchecker.domain.snapshot.backup.usecase

import android.content.ContentResolver
import android.net.Uri
import com.absinthe.libchecker.domain.snapshot.backup.archive.SnapshotArchiveUseCase
import com.absinthe.libchecker.utils.gzipBackup
import com.absinthe.libchecker.utils.withDocumentExportIo

class BackupSnapshotArchiveToUriUseCase(
  private val contentResolver: ContentResolver,
  private val snapshotArchive: SnapshotArchiveUseCase
) {

  suspend operator fun invoke(uri: Uri): SnapshotArchiveBackupResult = withDocumentExportIo {
    val itemCount = snapshotArchive.backup {
      contentResolver.openOutputStream(uri, WRITE_TRUNCATE_MODE)?.gzipBackup()
    } ?: return@withDocumentExportIo SnapshotArchiveBackupResult.Failed

    if (itemCount > 0) {
      SnapshotArchiveBackupResult.Success(itemCount)
    } else {
      SnapshotArchiveBackupResult.Empty
    }
  }

  private companion object {
    const val WRITE_TRUNCATE_MODE = "wt"
  }
}

sealed interface SnapshotArchiveBackupResult {
  data class Success(val itemCount: Int) : SnapshotArchiveBackupResult
  data object Empty : SnapshotArchiveBackupResult
  data object Failed : SnapshotArchiveBackupResult
}
