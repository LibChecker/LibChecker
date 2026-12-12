package com.absinthe.libchecker.data.snapshot

import android.database.sqlite.SQLiteBlobTooBigException
import android.os.SystemClock
import com.absinthe.libchecker.database.LCDao
import com.absinthe.libchecker.database.entity.SnapshotDiffStoringItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.SnapshotPublication
import com.absinthe.libchecker.database.entity.SnapshotTimestampCount
import com.absinthe.libchecker.database.entity.SnapshotUpdatedApp
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonKey
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonLists
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import timber.log.Timber

class LocalSnapshotRepository(
  private val dao: LCDao
) : SnapshotRepository {

  override fun observeTarget(requested: Long): Flow<SnapshotTimestampCount?> = dao.observeSnapshotTarget(requested)

  override fun observeTimeStamps(): Flow<List<TimeStampItem>> = dao.observeTimeStamps()

  override suspend fun recoverSelection(selection: SnapshotSelection) = withContext(Dispatchers.IO) {
    dao.snapshotTransaction {
      dao.pendingPublication()?.let { publication ->
        if (selection.acknowledge(publication)) {
          dao.acknowledgePublication()
        } else {
          Timber.w("Keeping pending snapshot selection for retry")
        }
      }
    }
  }

  override suspend fun publish(selection: SnapshotSelection, write: suspend () -> Long?) {
    recoverSelection(selection)
    val started = SystemClock.elapsedRealtime()
    try {
      dao.snapshotTransaction {
        write()?.let { timestamp ->
          dao.deleteAllSnapshotDiffItems()
          dao.recordPublication(SnapshotPublication(UUID.randomUUID().toString(), timestamp))
        }
      }
    } finally {
      Timber.d("Snapshot publication transaction: %d ms", SystemClock.elapsedRealtime() - started)
      // Cancellation can race the transaction result after SQLite has committed.
      withContext(NonCancellable) { recoverSelection(selection) }
    }
  }

  override suspend fun containsSnapshotTimestamp(timestamp: Long): Boolean = dao.containsSnapshotTimestamp(timestamp)

  override suspend fun getTimeStamps(): List<TimeStampItem> {
    return dao.getTimeStamps()
  }

  override suspend fun getTimeStamp(timestamp: Long): TimeStampItem? {
    return dao.getTimeStamp(timestamp)
  }

  override suspend fun getSnapshotCountsByTimestamp(): Map<Long, Int> {
    return dao.getSnapshotCountsByTimestamp().associateBy(keySelector = { it.timestamp }, valueTransform = { it.count })
  }

  override suspend fun getSnapshotLastUpdatedTimes(timestamp: Long): List<Long> {
    return dao.getSnapshotLastUpdatedTimes(timestamp)
  }

  override suspend fun getSnapshotUpdatedApps(timestamp: Long, fromInclusive: Long, toInclusive: Long): List<SnapshotUpdatedApp> {
    return dao.getSnapshotUpdatedApps(timestamp, fromInclusive, toInclusive)
  }

  // An oversized row must fail export instead of silently losing its components.
  override suspend fun forEachArchivePage(timestamp: Long, consume: (List<SnapshotItem>) -> Unit) {
    var page = dao.firstArchivePage(timestamp, ARCHIVE_PAGE_SIZE)
    while (page.isNotEmpty()) {
      currentCoroutineContext().ensureActive()
      consume(page.map { it.item })
      if (page.size < ARCHIVE_PAGE_SIZE) return
      currentCoroutineContext().ensureActive()
      val last = page.last()
      page = dao.nextArchivePage(timestamp, last.item.packageName, last.archiveId, ARCHIVE_PAGE_SIZE)
    }
  }

  override suspend fun getComparisonCandidates(oldTimestamp: Long, newTimestamp: Long, onlyPackage: String?): SnapshotComparisonLists? {
    val old = getComparisonKeys(oldTimestamp)
    if (old.isEmpty()) return null
    val new = getComparisonKeys(newTimestamp)
    if (new.isEmpty()) return null
    return SnapshotComparisonLists(
      comparisonDetails(oldTimestamp, old, new, onlyPackage),
      comparisonDetails(newTimestamp, new, old, onlyPackage)
    )
  }

  override suspend fun getComparisonKeys(timestamp: Long) = dao.getComparisonKeys(timestamp).associateBy { it.packageName }

  private suspend fun comparisonDetails(
    timestamp: Long,
    keys: Map<String, SnapshotComparisonKey>,
    other: Map<String, SnapshotComparisonKey>,
    onlyPackage: String?
  ): List<SnapshotItem> {
    val candidates = keys.filter { (name, key) ->
      if (onlyPackage != null && name != onlyPackage) return@filter false
      val peer = other[name]
      peer == null || key.versionCode != peer.versionCode || key.lastUpdatedTime != peer.lastUpdatedTime
    }
    return getComparisonDetails(timestamp, candidates, keys.size)
  }

  override suspend fun getComparisonDetails(
    timestamp: Long,
    candidates: Map<String, SnapshotComparisonKey>,
    packageCount: Int
  ): List<SnapshotItem> {
    if (candidates.isEmpty()) return emptyList()
    if (candidates.size == packageCount) return getSnapshots(timestamp)
    val candidateIds = candidates.values.mapTo(linkedSetOf()) { it.id }
    return try {
      // An oversized row anywhere in the timestamp used to switch that side to summaries.
      // Probe unusually large skipped rows with the real projection and platform cursor.
      val wide = dao.getWideComparisonRowIds(timestamp, WIDE_ROW_PROBE_BYTES)
      for (batch in wide.filterNot { it in candidateIds }.chunked(8)) {
        dao.getSnapshotsByIds(batch)
      }
      candidateIds.chunked(500).flatMap { dao.getSnapshotsByIds(it) }
    } catch (e: SQLiteBlobTooBigException) {
      Timber.w(e, "Snapshot comparison rows are too large, fallback to summaries: $timestamp")
      getSnapshotSummaries(timestamp).filter { it.packageName in candidates }
    }
  }

  override suspend fun getSnapshots(timestamp: Long): List<SnapshotItem> {
    return runCatching {
      dao.getSnapshots(timestamp)
    }.getOrElse { e ->
      if (e !is SQLiteBlobTooBigException) throw e
      Timber.w(e, "Snapshot rows are too large, fallback to summaries: $timestamp")
      getSnapshotSummaries(timestamp)
    }
  }

  override suspend fun getSnapshots(timestamp: Long, packageNames: List<String>): List<SnapshotItem> {
    if (packageNames.isEmpty()) return emptyList()
    return runCatching {
      dao.getSnapshots(timestamp, packageNames)
    }.getOrElse { e ->
      if (e !is SQLiteBlobTooBigException) throw e
      // Preserve the per-row summary fallback for oversized archive rows.
      packageNames.mapNotNull { getSnapshot(timestamp, it) }
    }
  }

  override suspend fun getSnapshotSummaries(timestamp: Long): List<SnapshotItem> {
    return dao.getSnapshotSummaries(timestamp).map { it.toSnapshotItem() }
  }

  override suspend fun getSnapshot(timestamp: Long, packageName: String): SnapshotItem? {
    return runCatching {
      dao.getSnapshot(timestamp, packageName)
    }.getOrElse { e ->
      if (e !is SQLiteBlobTooBigException) throw e
      Timber.w(e, "Snapshot row is too large, fallback to summary: $timestamp, $packageName")
      dao.getSnapshotSummary(timestamp, packageName)?.toSnapshotItem()
    }
  }

  override suspend fun getSnapshotDiff(packageName: String): SnapshotDiffStoringItem? {
    return dao.getSnapshotDiff(packageName)
  }

  override suspend fun getSnapshotDiffs(names: List<String>): List<SnapshotDiffStoringItem> {
    if (names.isEmpty()) return emptyList()
    return dao.getSnapshotDiffs(names)
  }

  override suspend fun getTrackItems(): List<TrackItem> {
    return dao.getTrackItems()
  }

  override suspend fun insertSnapshots(items: List<SnapshotItem>) {
    dao.insertSnapshots(items)
  }

  override suspend fun insertTimeStamp(item: TimeStampItem) {
    dao.insert(item)
  }

  override suspend fun insertSnapshotDiff(item: SnapshotDiffStoringItem) {
    dao.insertSnapshotDiff(item)
  }

  override suspend fun publishSnapshotDiffs(items: List<SnapshotDiffStoringItem>, installedPackages: Set<String>) {
    dao.publishSnapshotDiffs(items, installedPackages)
  }

  override suspend fun insertTrackItem(item: TrackItem) {
    dao.insert(item)
  }

  override suspend fun updateRepresentativeApps(item: TimeStampItem, expected: String?) {
    dao.updateRepresentativeApps(item.timestamp, expected, item.topApps)
  }

  override suspend fun deleteSnapshotsAndTimeStamp(timestamp: Long) {
    dao.deleteSnapshot(timestamp)
  }

  override suspend fun deleteTrackItem(item: TrackItem) {
    dao.delete(item)
  }

  override suspend fun retainLatestSnapshots(count: Int, keep: Long?) {
    dao.retainLatest(count, keep)
  }

  override suspend fun deleteDuplicateSnapshotItems(timestamps: Set<Long>) {
    // The archive transaction spans every batch. Room binds each timestamp twice.
    for (batch in timestamps.chunked(400)) {
      dao.deleteDuplicateSnapshotItems(batch)
    }
  }

  override suspend fun deleteSnapshotDiff(packageName: String) {
    dao.deleteSnapshotDiff(packageName)
  }

  override suspend fun deleteAllSnapshotDiffItems() {
    dao.deleteAllSnapshotDiffItems()
  }

  private companion object {
    const val WIDE_ROW_PROBE_BYTES = 64 * 1024
    const val ARCHIVE_PAGE_SIZE = 64
  }
}
