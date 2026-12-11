package com.absinthe.libchecker.domain.snapshot.backup.usecase

import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupRestoreResult
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupRestorer
import com.absinthe.libchecker.domain.snapshot.backup.repository.StagedSnapshotBackup
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureBaseline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import timber.log.Timber

class RestoreSnapshotDatabaseBackupUseCase(
  private val databaseBackupRestorer: SnapshotDatabaseBackupRestorer,
  private val baseline: SnapshotCaptureBaseline,
  private val invalidateApps: () -> Unit,
  private val notifyTracks: () -> Unit,
  private val reconcileSelection: suspend () -> Unit
) {
  suspend operator fun invoke(backup: StagedSnapshotBackup): SnapshotDatabaseBackupRestoreResult = withContext(Dispatchers.IO + NonCancellable) {
    // Finish an approved replacement even if the requesting view closes.
    databaseBackupRestorer.restore(backup) { replace ->
      baseline.restore {
        replace()
        refresh("app list", invalidateApps)
        refresh("tracked packages", notifyTracks)
        refresh("snapshot selection") { reconcileSelection() }
      }
    }
  }

  // Each observer needs its own notification even if another fails after commit.
  private inline fun refresh(target: String, action: () -> Unit) {
    try {
      action()
    } catch (failure: Exception) {
      Timber.e(failure, "Could not refresh %s after database restore", target)
    }
  }
}
