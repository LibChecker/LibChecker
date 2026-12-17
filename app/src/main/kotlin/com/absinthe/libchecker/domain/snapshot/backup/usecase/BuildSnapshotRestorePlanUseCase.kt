package com.absinthe.libchecker.domain.snapshot.backup.usecase

import android.content.ContentResolver
import android.net.Uri
import com.absinthe.libchecker.domain.snapshot.backup.repository.StagedSnapshotBackup
import com.absinthe.libchecker.utils.stageSnapshotBackup
import java.io.DataInputStream
import java.io.EOFException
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

  internal suspend fun <T> withStagedBackup(
    uri: Uri,
    consume: suspend (SnapshotRestorePlan, StagedSnapshotBackup) -> T
  ): T = withContext(Dispatchers.IO) {
    val stage = Files.createTempDirectory(directory.toPath(), "snapshot-input-").toFile()
    val file = File(stage, "backup")
    try {
      requireNotNull(contentResolver.openInputStream(uri)).use { source ->
        source.stageSnapshotBackup(file)
      }
      consume(detectSnapshotRestorePlan(file.inputStream()), StagedSnapshotBackup(file))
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
    val path = uri.path?.lowercase()?.removeSuffix(".gz") ?: return false
    return uri.scheme == ContentResolver.SCHEME_CONTENT &&
      (path.endsWith(SNAPSHOT_ARCHIVE_EXTENSION) || path.endsWith(DATABASE_BACKUP_EXTENSION))
  }
}

private const val DATABASE_BACKUP_EXTENSION = ".sqlite3"
private const val SNAPSHOT_ARCHIVE_EXTENSION = ".lcss"
private val SQLITE_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

internal fun detectSnapshotRestorePlan(input: InputStream): SnapshotRestorePlan {
  val header = ByteArray(SQLITE_HEADER.size)
  DataInputStream(input).use {
    try {
      it.readFully(header)
    } catch (_: EOFException) {
      return SnapshotRestorePlan.ArchiveBackup
    }
  }
  return if (header.contentEquals(SQLITE_HEADER)) SnapshotRestorePlan.DatabaseBackup else SnapshotRestorePlan.ArchiveBackup
}

sealed interface SnapshotRestorePlan {
  data object DatabaseBackup : SnapshotRestorePlan
  data object ArchiveBackup : SnapshotRestorePlan
}
