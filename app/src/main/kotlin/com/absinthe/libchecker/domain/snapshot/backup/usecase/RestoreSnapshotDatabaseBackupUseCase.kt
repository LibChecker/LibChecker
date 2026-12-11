package com.absinthe.libchecker.domain.snapshot.backup.usecase

import android.content.ContentResolver
import android.net.Uri
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupRestoreResult
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupRestorer
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureBaseline
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import timber.log.Timber

class RestoreSnapshotDatabaseBackupUseCase(
  private val contentResolver: ContentResolver,
  private val databaseBackupRestorer: SnapshotDatabaseBackupRestorer,
  private val baseline: SnapshotCaptureBaseline,
  private val onRestored: suspend () -> Unit
) {

  suspend operator fun invoke(
    uri: Uri,
    cacheDir: File
  ): SnapshotDatabaseBackupRestoreResult? = withContext(Dispatchers.IO) {
    val file = File.createTempFile("restore-", ".sqlite3", cacheDir)
    try {
      val input = contentResolver.openInputStream(uri) ?: return@withContext null
      input.use { source -> file.outputStream().use { source.copyTo(it) } }
      restoreStaged(file)
    } finally {
      file.delete()
    }
  }

  internal suspend fun restoreStaged(file: File): SnapshotDatabaseBackupRestoreResult = withContext(Dispatchers.IO + NonCancellable) {
    // Finish an approved replacement even if the requesting view closes.
    baseline.restore {
      databaseBackupRestorer.restore(file).also { restored ->
        if (restored.success) {
          // The transaction has committed. A refresh failure cannot roll it back.
          try {
            onRestored()
          } catch (failure: Exception) {
            Timber.e(failure, "Could not refresh state after database restore")
          }
        }
      }
    }
  }
}
