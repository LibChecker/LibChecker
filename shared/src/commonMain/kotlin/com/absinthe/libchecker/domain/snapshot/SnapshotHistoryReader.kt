package com.absinthe.libchecker.domain.snapshot

import com.absinthe.libchecker.domain.snapshot.model.SnapshotTimestampCount

data class SnapshotHistoryPage(val timestamps: List<SnapshotTimestampCount>, val total: Int)

interface SnapshotHistoryReader {
  suspend fun page(offset: Int, limit: Int): SnapshotHistoryPage
  suspend fun hasPopulatedSnapshot(timestamp: Long): Boolean
}
