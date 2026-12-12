package com.absinthe.libchecker.domain.snapshot.backup.usecase

import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.backup.model.SnapshotBackupTarget
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseFileRepository
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import timber.log.Timber

class GetSnapshotBackupTargetUseCase(
  private val databaseFileRepository: SnapshotDatabaseFileRepository,
  private val snapshotRepository: SnapshotRepository
) {

  suspend operator fun invoke(): SnapshotBackupTarget {
    if (snapshotRepository.getTimeStamps().isEmpty()) {
      return SnapshotBackupTarget.Empty
    }

    val size = runCatching { databaseFileRepository.getDatabaseSizeBytes() }.getOrElseRecoverable {
      // Never broaden a snapshot-only export to a whole database when size is unknown.
      Timber.w(it, "Could not measure the snapshot database")
      0L
    }
    return if (size > LARGE_DATABASE_THRESHOLD_BYTES) {
      SnapshotBackupTarget.Database
    } else {
      SnapshotBackupTarget.Archive(buildSnapshotBackupFileName("lcss"))
    }
  }

  private companion object {
    private const val LARGE_DATABASE_THRESHOLD_BYTES = 100L * 1024 * 1024
  }
}
