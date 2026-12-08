package com.absinthe.libchecker.domain.snapshot.backup.usecase

import android.content.ContentResolver
import android.net.Uri
import com.absinthe.libchecker.domain.snapshot.backup.archive.SnapshotArchiveUseCase

class BackupSnapshotArchiveToUriUseCase(
  private val contentResolver: ContentResolver,
  private val snapshotArchive: SnapshotArchiveUseCase
) {

  suspend operator fun invoke(uri: Uri): SnapshotArchiveBackupResult {
    var opened = false
    val itemCount = runCatching {
      snapshotArchive.backup {
        contentResolver.openOutputStream(uri, WRITE_TRUNCATE_MODE).also { opened = it != null }
      }
    }.onFailure {
      if (opened) deleteDocument(uri)
    }.getOrThrow() ?: return SnapshotArchiveBackupResult.Failed

    return if (itemCount > 0) {
      SnapshotArchiveBackupResult.Success(itemCount)
    } else {
      SnapshotArchiveBackupResult.Empty
    }
  }

  private fun deleteDocument(uri: Uri) {
    runCatching {
      contentResolver.delete(uri, null, null)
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
