package com.absinthe.libchecker.data.snapshot

import androidx.room3.withReadTransaction
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.domain.snapshot.SnapshotHistoryPage
import com.absinthe.libchecker.domain.snapshot.SnapshotHistoryReader

class RoomSnapshotHistoryReader(private val database: LCDatabase) : SnapshotHistoryReader {
  private val dao = database.lcDao()

  override suspend fun page(offset: Int, limit: Int): SnapshotHistoryPage = database.withReadTransaction {
    SnapshotHistoryPage(dao.getTimestampPage(offset, limit), dao.getTimestampCount())
  }

  override suspend fun hasPopulatedSnapshot(timestamp: Long): Boolean = dao.hasPopulatedSnapshot(timestamp)
}
