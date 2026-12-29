package com.absinthe.libchecker.data.snapshot

import android.database.sqlite.SQLiteBlobTooBigException
import android.os.SystemClock
import androidx.room3.RoomRawQuery
import com.absinthe.libchecker.database.LCDao
import com.absinthe.libchecker.database.entity.SnapshotDiffStoringItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.SnapshotPublication
import com.absinthe.libchecker.database.entity.SnapshotTimestampCount
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.snapshot.SnapshotCaptureSource
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotUpdateInterval
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonKey
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonLists
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotUpdatedApp
import kotlin.uuid.Uuid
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
          dao.recordPublication(SnapshotPublication(Uuid.random().toString(), timestamp))
        }
      }
    } finally {
      Timber.d("Snapshot publication transaction: %d ms", SystemClock.elapsedRealtime() - started)
      // Cancellation can race the transaction result after SQLite has committed.
      withContext(NonCancellable) { recoverSelection(selection) }
    }
  }

  override suspend fun containsSnapshotTimestamp(timestamp: Long): Boolean = dao.containsSnapshotTimestamp(timestamp)

  override suspend fun timestampCount(): Int = dao.getTimestampCount()

  override suspend fun hasTimestamp(timestamp: Long): Boolean = dao.hasTimestamp(timestamp)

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

  override suspend fun getSnapshotUpdatedApps(intervals: List<SnapshotUpdateInterval>): List<SnapshotUpdatedApp> {
    if (intervals.isEmpty()) return emptyList()
    // Keep the small interval set on the outside of the indexed timestamp lookup.
    // An imported oversized label should not hide updates for an entire interval.
    val sql = """
      WITH intervals(ts, lowerBound, upperBound) AS (VALUES ${intervals.joinToString { "(?,?,?)" }})
      SELECT s.packageName, CASE WHEN length(CAST(s.label AS BLOB)) <= 131072 THEN s.label ELSE s.packageName END AS label,
             s.lastUpdatedTime, s.timeStamp AS timestamp
      FROM intervals i CROSS JOIN snapshot_table s
      WHERE s.timeStamp = i.ts AND s.lastUpdatedTime BETWEEN i.lowerBound AND i.upperBound
      ORDER BY i.ts, s.packageName, s.id
    """
    val query = RoomRawQuery(sql) { statement ->
      var index = 1
      for (interval in intervals) {
        statement.bindLong(index++, interval.timestamp)
        statement.bindLong(index++, interval.fromInclusive)
        statement.bindLong(index++, interval.toInclusive)
      }
    }
    return dao.getSnapshotUpdatedApps(query)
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
    val old = getComparisonKeys(oldTimestamp, onlyPackage) ?: return null
    val new = getComparisonKeys(newTimestamp, onlyPackage) ?: return null
    val budget = RecoveryBudget()
    return SnapshotComparisonLists(
      comparisonDetails(oldTimestamp, old, new, onlyPackage, budget),
      comparisonDetails(newTimestamp, new, old, onlyPackage, budget)
    )
  }

  override suspend fun getComparisonKeys(timestamp: Long, onlyPackage: String?): Map<String, SnapshotComparisonKey>? {
    if (onlyPackage == null) return dao.getComparisonKeys(timestamp).takeIf { it.isNotEmpty() }?.associateBy { it.packageName }
    val key = dao.getComparisonKey(timestamp, onlyPackage)
    if (key != null) return mapOf(onlyPackage to key)
    return if (dao.hasSnapshotRows(timestamp)) emptyMap() else null
  }

  private suspend fun comparisonDetails(
    timestamp: Long,
    keys: Map<String, SnapshotComparisonKey>,
    other: Map<String, SnapshotComparisonKey>,
    onlyPackage: String?,
    budget: RecoveryBudget
  ): List<SnapshotItem> {
    val candidates = keys.filter { (name, key) ->
      val peer = other[name]
      peer == null || key.versionCode != peer.versionCode || key.lastUpdatedTime != peer.lastUpdatedTime
    }
    return loadCandidates(timestamp, candidates, keys.size.takeIf { onlyPackage == null }, budget)
  }

  override suspend fun getComparisonDetails(
    timestamp: Long,
    candidates: Map<String, SnapshotComparisonKey>,
    packageCount: Int?
  ) = loadCandidates(timestamp, candidates, packageCount, RecoveryBudget())

  private suspend fun loadCandidates(
    timestamp: Long,
    candidates: Map<String, SnapshotComparisonKey>,
    packageCount: Int?,
    budget: RecoveryBudget
  ): List<SnapshotItem> {
    if (candidates.isEmpty()) return emptyList()
    if (candidates.size == packageCount) {
      try {
        return dao.getSnapshots(timestamp)
      } catch (_: SQLiteBlobTooBigException) {
        // Retry only the winning IDs, just as for a sparse change set.
      }
    }
    return loadRows(candidates.values.map { it.id }, budget)
  }

  // Only charge fallback text, conservatively as UTF-16. A failed batch must not
  // penalize ordinary rows, and recursive splits must not reset the allowance.
  private class RecoveryBudget {
    var chars = (minOf(Runtime.getRuntime().maxMemory() / 8, 32L * 1024 * 1024) / 2).toInt()
  }

  private suspend fun loadRows(ids: List<Long>, budget: RecoveryBudget) = ids.chunked(500).flatMap { readBatch(it, budget) }

  private suspend fun readBatch(ids: List<Long>, budget: RecoveryBudget): List<SnapshotItem> {
    currentCoroutineContext().ensureActive()
    return try {
      dao.getSnapshotsByIds(ids)
    } catch (_: SQLiteBlobTooBigException) {
      // Split only failing batches. IDs arrive in package order, including duplicates.
      if (ids.size == 1) return listOf(readWideRow(ids.single(), budget))
      val middle = ids.size / 2
      readBatch(ids.subList(0, middle), budget) + readBatch(ids.subList(middle, ids.size), budget)
    }
  }

  private suspend fun readWideRow(id: Long, budget: RecoveryBudget): SnapshotItem {
    var remaining = minOf(MAX_ROW_CHARS, budget.chars)
    suspend fun field(name: String): String? {
      if (remaining == 0) return null
      return try {
        buildString {
          var start = 1
          do {
            currentCoroutineContext().ensureActive()
            val part = dao.getSnapshotTextChunk(id, name, start, CHUNK_SIZE, remaining) ?: return null
            // SQLite's early length check counts supplementary code points only once.
            if (part.length > remaining - length) return null
            append(part)
            // SQLite substr() on TEXT counts code points, not Java UTF-16 units.
            start += CHUNK_SIZE
          } while (part.length >= CHUNK_SIZE && part.codePointCount(0, part.length) == CHUNK_SIZE)
        }.also {
          remaining -= it.length
          budget.chars -= it.length
        }
      } catch (e: SQLiteBlobTooBigException) {
        Timber.w(e, "Unable to read snapshot field %s for row %d", name, id)
        null
      }
    }

    val header = dao.getSnapshotHeader(id)
    val label = field("label")
    val versionName = field("versionName")
    val summary = header.copy(label = label ?: header.packageName, versionName = versionName.orEmpty()).toSnapshotItem()
    if (label == null || versionName == null) return summary
    // Discard partial prefixes. The empty string means unknown, never a real empty array.
    return summary.copy(
      nativeLibs = field("nativeLibs").orEmpty(),
      services = field("services").orEmpty(),
      activities = field("activities").orEmpty(),
      receivers = field("receivers").orEmpty(),
      providers = field("providers").orEmpty(),
      permissions = field("permissions").orEmpty(),
      metadata = field("metadata").orEmpty(),
      dexInfo = field("dexInfo").orEmpty(),
      resourceInfo = field("resourceInfo").orEmpty()
    )
  }

  override suspend fun getSnapshots(timestamp: Long): List<SnapshotItem> {
    return runCatching {
      dao.getSnapshots(timestamp)
    }.getOrElse { e ->
      if (e !is SQLiteBlobTooBigException) throw e
      loadRows(dao.getComparisonKeys(timestamp).map { it.id }, RecoveryBudget())
    }
  }

  override suspend fun getSnapshots(timestamp: Long, packageNames: List<String>): List<SnapshotItem> {
    if (packageNames.isEmpty()) return emptyList()
    return runCatching {
      dao.getSnapshots(timestamp, packageNames)
    }.getOrElse { e ->
      if (e !is SQLiteBlobTooBigException) throw e
      // Preserve the first matching row used by capture for duplicate names.
      val budget = RecoveryBudget()
      packageNames.mapNotNull { readSnapshot(timestamp, it, budget) }
    }
  }

  override suspend fun getCaptureSources(timestamp: Long): List<SnapshotCaptureSource> {
    return dao.getCaptureSummaries(timestamp).map { SnapshotCaptureSource(it.summary.toSnapshotItem(), it.sourceId, it.hasPayload) }
  }

  override suspend fun copySnapshotRows(previous: Long, sourceIds: List<Long>, timestamp: Long) {
    dao.copySnapshotRows(previous, sourceIds, timestamp)
  }

  override suspend fun snapshotRowCount(timestamp: Long): Int = dao.snapshotRowCount(timestamp)

  override suspend fun getSnapshotSummaries(timestamp: Long): List<SnapshotItem> {
    return dao.getSnapshotSummaries(timestamp).map { it.toSnapshotItem() }
  }

  override suspend fun getSnapshot(timestamp: Long, packageName: String) = readSnapshot(timestamp, packageName, RecoveryBudget())

  override suspend fun getSnapshotPair(previous: Long?, current: Long, packageName: String): Pair<SnapshotItem?, SnapshotItem?> {
    val budget = RecoveryBudget()
    val before = previous?.let { readSnapshot(it, packageName, budget) }
    return before to readSnapshot(current, packageName, budget)
  }

  private suspend fun readSnapshot(timestamp: Long, packageName: String, budget: RecoveryBudget): SnapshotItem? {
    try {
      return dao.getSnapshot(timestamp, packageName)
    } catch (_: SQLiteBlobTooBigException) {
      // Unlike batch comparisons, a standalone package refresh need not hold
      // the history lock. A restore can reuse the same ID between chunks.
      var row: SnapshotItem? = null
      dao.snapshotTransaction {
        row = dao.getSnapshotId(timestamp, packageName)?.let { readWideRow(it, budget) }
      }
      return row
    }
  }

  override suspend fun getSnapshotDiff(packageName: String): SnapshotDiffStoringItem? {
    return dao.getSnapshotDiff(packageName)
  }

  override suspend fun getSnapshotDiffs(names: List<String>): List<SnapshotDiffStoringItem> {
    if (names.isEmpty()) return emptyList()
    return dao.getSnapshotDiffs(names)
  }

  override suspend fun getTrackItem(packageName: String) = dao.getTrackItem(packageName)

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
    const val MAX_ROW_CHARS = 8 * 1024 * 1024
    const val CHUNK_SIZE = 64 * 1024
    const val ARCHIVE_PAGE_SIZE = 64
  }
}
