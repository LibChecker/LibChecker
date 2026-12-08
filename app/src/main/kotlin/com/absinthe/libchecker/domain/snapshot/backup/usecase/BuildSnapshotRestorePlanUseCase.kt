package com.absinthe.libchecker.domain.snapshot.backup.usecase

import android.content.ContentResolver
import android.net.Uri
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class BuildSnapshotRestorePlanUseCase(
  private val contentResolver: ContentResolver
) {

  suspend operator fun invoke(uri: Uri): SnapshotRestorePlan = withContext(Dispatchers.IO) {
    detectSnapshotRestorePlan(uri.path) { contentResolver.openInputStream(uri) }
  }

  internal suspend fun <T> withStagedBackup(
    uri: Uri,
    cacheDir: File,
    consume: suspend (SnapshotRestorePlan, File) -> T
  ): T = withContext(Dispatchers.IO) {
    val file = File.createTempFile("snapshot-input-", ".tmp", cacheDir)
    try {
      requireNotNull(contentResolver.openInputStream(uri)).use { source ->
        file.outputStream().use { source.copyTo(it) }
      }
      consume(detectSnapshotRestorePlan(uri.path) { file.inputStream() }, file)
    } finally {
      file.delete()
    }
  }

  fun shouldRestoreFromLaunchUri(uri: Uri): Boolean {
    return uri.scheme == ContentResolver.SCHEME_CONTENT &&
      (
        uri.path?.endsWith(SNAPSHOT_ARCHIVE_EXTENSION, ignoreCase = true) == true ||
          uri.path?.endsWith(DATABASE_BACKUP_EXTENSION, ignoreCase = true) == true
        )
  }
}

private const val DATABASE_BACKUP_EXTENSION = ".sqlite3"
private const val SNAPSHOT_ARCHIVE_EXTENSION = ".lcss"
private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

internal fun detectSnapshotRestorePlan(path: String?, open: () -> InputStream?): SnapshotRestorePlan {
  if (path?.endsWith(DATABASE_BACKUP_EXTENSION, ignoreCase = true) == true) {
    return SnapshotRestorePlan.DatabaseBackup
  }
  val isDatabase = runCatching {
    open()?.use { input ->
      val header = ByteArray(SQLITE_HEADER.size)
      DataInputStream(input).readFully(header)
      header.contentEquals(SQLITE_HEADER)
    } == true
  }.getOrDefault(false)
  return if (isDatabase) SnapshotRestorePlan.DatabaseBackup else SnapshotRestorePlan.ArchiveBackup
}

sealed interface SnapshotRestorePlan {
  data object DatabaseBackup : SnapshotRestorePlan
  data object ArchiveBackup : SnapshotRestorePlan
}
