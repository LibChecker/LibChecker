package com.absinthe.libchecker.domain.snapshot.backup.usecase

import android.content.ContentResolver
import android.net.Uri
import com.absinthe.libchecker.domain.snapshot.backup.repository.StagedSnapshotBackup
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

class BuildSnapshotRestorePlanUseCase(
  private val contentResolver: ContentResolver,
  stagingDirectory: File
) {
  // One owner per process. Reclaim interrupted imports before the first new transfer.
  private val directory by lazy {
    check(stagingDirectory.isDirectory || stagingDirectory.mkdirs())
    stagingDirectory.listFiles().orEmpty().filter { it.name.startsWith("snapshot-input-") }.forEach(::removeStage)
    stagingDirectory
  }

  suspend operator fun invoke(uri: Uri): SnapshotRestorePlan = withContext(Dispatchers.IO) {
    detectSnapshotRestorePlan(uri.path) { contentResolver.openInputStream(uri) }
  }

  internal suspend fun <T> withStagedBackup(
    uri: Uri,
    consume: suspend (SnapshotRestorePlan, StagedSnapshotBackup) -> T
  ): T = withContext(Dispatchers.IO) {
    val stage = Files.createTempDirectory(directory.toPath(), "snapshot-input-").toFile()
    val file = File(stage, "backup")
    try {
      requireNotNull(contentResolver.openInputStream(uri)).use { source ->
        file.outputStream().use { source.copyTo(it) }
      }
      consume(detectSnapshotRestorePlan(uri.path) { file.inputStream() }, StagedSnapshotBackup(file))
    } finally {
      removeStage(stage)
    }
  }

  private fun removeStage(stage: File) {
    // The private directory owns the input, SQLite journals and Room lock files.
    stage.listFiles().orEmpty().forEach { it.delete() }
    if (!stage.delete()) Timber.w("Could not remove staged restore directory %s", stage.name)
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
