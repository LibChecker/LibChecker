package com.absinthe.libchecker.domain.snapshot.backup.repository

interface SnapshotDatabaseFileRepository {
  suspend fun getDatabaseSizeBytes(): Long
}
