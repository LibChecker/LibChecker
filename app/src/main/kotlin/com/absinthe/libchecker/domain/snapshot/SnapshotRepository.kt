package com.absinthe.libchecker.domain.snapshot

import com.absinthe.libchecker.database.entity.SnapshotDiffStoringItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.SnapshotTimestampCount
import com.absinthe.libchecker.database.entity.SnapshotUpdatedApp
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonKey
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonLists
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import kotlinx.coroutines.flow.Flow

data class SnapshotUpdateInterval(val timestamp: Long, val fromInclusive: Long, val toInclusive: Long)

interface SnapshotRepository {
  fun observeTarget(requested: Long): Flow<SnapshotTimestampCount?>

  fun observeTimeStamps(): Flow<List<TimeStampItem>>
  suspend fun recoverSelection(selection: SnapshotSelection)
  suspend fun publish(selection: SnapshotSelection, write: suspend () -> Long?)
  suspend fun containsSnapshotTimestamp(timestamp: Long): Boolean
  suspend fun getTimeStamps(): List<TimeStampItem>
  suspend fun timestampCount(): Int = getTimeStamps().size
  suspend fun hasTimestamp(timestamp: Long): Boolean = getTimeStamp(timestamp) != null
  suspend fun getTimeStamp(timestamp: Long): TimeStampItem?
  suspend fun getSnapshotCountsByTimestamp(): Map<Long, Int>
  suspend fun getSnapshotLastUpdatedTimes(timestamp: Long): List<Long>
  suspend fun getSnapshotUpdatedApps(intervals: List<SnapshotUpdateInterval>): List<SnapshotUpdatedApp>
  suspend fun getComparisonCandidates(oldTimestamp: Long, newTimestamp: Long, onlyPackage: String? = null): SnapshotComparisonLists?
  suspend fun getComparisonKeys(timestamp: Long): Map<String, SnapshotComparisonKey>
  suspend fun getComparisonDetails(timestamp: Long, candidates: Map<String, SnapshotComparisonKey>, packageCount: Int): List<SnapshotItem>
  suspend fun getSnapshots(timestamp: Long): List<SnapshotItem>
  suspend fun forEachArchivePage(timestamp: Long, consume: (List<SnapshotItem>) -> Unit)
  suspend fun getSnapshots(timestamp: Long, packageNames: List<String>): List<SnapshotItem>
  suspend fun getSnapshotSummaries(timestamp: Long): List<SnapshotItem>
  suspend fun getSnapshot(timestamp: Long, packageName: String): SnapshotItem?
  suspend fun getSnapshotPair(previous: Long?, current: Long, packageName: String): Pair<SnapshotItem?, SnapshotItem?> = previous?.let { getSnapshot(it, packageName) } to getSnapshot(current, packageName)
  suspend fun getSnapshotDiff(packageName: String): SnapshotDiffStoringItem?
  suspend fun getSnapshotDiffs(names: List<String>): List<SnapshotDiffStoringItem>
  suspend fun getTrackItems(): List<TrackItem>
  suspend fun insertSnapshots(items: List<SnapshotItem>)
  suspend fun insertTimeStamp(item: TimeStampItem)
  suspend fun insertSnapshotDiff(item: SnapshotDiffStoringItem)
  suspend fun publishSnapshotDiffs(items: List<SnapshotDiffStoringItem>, installedPackages: Set<String>)
  suspend fun insertTrackItem(item: TrackItem)
  suspend fun updateRepresentativeApps(item: TimeStampItem, expected: String?)
  suspend fun deleteSnapshotsAndTimeStamp(timestamp: Long)
  suspend fun deleteTrackItem(item: TrackItem)
  suspend fun retainLatestSnapshots(count: Int, keep: Long? = null)
  suspend fun deleteDuplicateSnapshotItems(timestamps: Set<Long>)
  suspend fun deleteSnapshotDiff(packageName: String)
  suspend fun deleteAllSnapshotDiffItems()
}
