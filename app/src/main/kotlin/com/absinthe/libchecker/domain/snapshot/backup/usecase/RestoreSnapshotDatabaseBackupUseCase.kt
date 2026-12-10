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

class RestoreSnapshotDatabaseBackupUseCase(
  private val contentResolver: ContentResolver,
  private val databaseBackupRestorer: SnapshotDatabaseBackupRestorer,
  private val baseline: SnapshotCaptureBaseline,
  private val onDatabaseClosed: (restored: Boolean) -> Unit
) {

  suspend operator fun invoke(
    uri: Uri,
    cacheDir: File
  ): SnapshotDatabaseBackupRestoreResult? = withContext(Dispatchers.IO) {
    val file = File.createTempFile("restore-", ".sqlite3", cacheDir)
    val result = try {
      val input = contentResolver.openInputStream(uri) ?: return@withContext null
      input.use { source -> file.outputStream().use { source.copyTo(it) } }
      restoreStaged(file)
    } finally {
      file.delete()
    }
    result
  }

  internal suspend fun restoreStaged(file: File): SnapshotDatabaseBackupRestoreResult = withContext(Dispatchers.IO + NonCancellable) {
    // Once an approved replacement starts, complete it and restart even if its UI closes.
    baseline.restore {
      databaseBackupRestorer.restore(file).also { restored ->
        if (restored.requiresRestart) {
          // ProcessPhoenix may terminate this process before the caller's finally block.
          file.delete()
          onDatabaseClosed(restored.success)
        }
      }
    }
  }
}
