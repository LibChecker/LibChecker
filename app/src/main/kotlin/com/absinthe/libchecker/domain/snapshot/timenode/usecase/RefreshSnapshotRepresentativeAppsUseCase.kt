package com.absinthe.libchecker.domain.snapshot.timenode.usecase

import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotRepresentativeApps

class RefreshSnapshotRepresentativeAppsUseCase(
  private val snapshotRepository: SnapshotRepository,
  private val selectRepresentativeApps: SelectSnapshotRepresentativeAppsUseCase
) {

  suspend fun forCapture(currentItems: List<SnapshotItem>, previousTimestamp: Long): String {
    val previous = if (previousTimestamp > 0L) snapshotRepository.getSnapshotSummaries(previousTimestamp) else emptyList()
    return SnapshotRepresentativeApps.encode(selectRepresentativeApps(previous, currentItems, getTrackPackageNames()))
  }

  suspend operator fun invoke(timeStamps: List<TimeStampItem>): List<TimeStampItem> {
    if (timeStamps.none { SnapshotRepresentativeApps.needsRefresh(it.topApps) }) {
      return timeStamps
    }

    return SnapshotWrites.exclusive { refreshLocked() }
  }

  // Archive import already owns the history lock and must keep this work in its transaction.
  internal suspend fun refreshLocked(): List<TimeStampItem> {
    val timeStamps = snapshotRepository.getTimeStamps()
    val sortedTimeStamps = timeStamps.sortedBy(TimeStampItem::timestamp)
    var previousItems = emptyList<SnapshotItem>()
    val trackPackageNames = getTrackPackageNames()
    val updates = mutableMapOf<Long, TimeStampItem>()
    for ((index, item) in sortedTimeStamps.withIndex()) {
      val refresh = SnapshotRepresentativeApps.needsRefresh(item.topApps)
      val nextNeedsPrevious = sortedTimeStamps.getOrNull(index + 1)?.let {
        SnapshotRepresentativeApps.needsRefresh(it.topApps)
      } == true
      val currentItems = if (refresh || nextNeedsPrevious) snapshotRepository.getSnapshotSummaries(item.timestamp) else emptyList()
      if (refresh) {
        val updated = item.copy(
          topApps = SnapshotRepresentativeApps.encode(selectRepresentativeApps(previousItems, currentItems, trackPackageNames))
        )
        snapshotRepository.updateRepresentativeApps(updated, expected = item.topApps)
        updates[item.timestamp] = updated
      }
      previousItems = if (nextNeedsPrevious) currentItems else emptyList()
    }
    return timeStamps.map { updates[it.timestamp] ?: it }
  }

  private suspend fun getTrackPackageNames(): Set<String> {
    return snapshotRepository.getTrackItems()
      .asSequence()
      .map { it.packageName }
      .toSet()
  }
}
