package com.absinthe.libchecker.domain.snapshot.display

import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository

class SnapshotDashboardCounter(
  private val snapshotRepository: SnapshotRepository,
  private val installedAppRepository: InstalledAppRepository
) {

  suspend operator fun invoke(timestamp: Long, knownCount: Int? = null): SnapshotDashboardCount {
    return SnapshotDashboardCount(
      snapshotCount = knownCount ?: snapshotRepository.getSnapshotCountsByTimestamp()[timestamp] ?: 0,
      appCount = installedAppRepository.getApplicationCount()
    )
  }
}

data class SnapshotDashboardCount(
  val snapshotCount: Int,
  val appCount: Int
)
