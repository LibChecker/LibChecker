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
    if (candidates.size == packageCount) {
      try {
        return dao.getSnapshots(timestamp)
      } catch (_: SQLiteBlobTooBigException) {
        // Retry only the winning IDs, just as for a sparse change set.
      }
    }
    return loadRows(candidates.values.map { it.id })
  }

  private suspend fun loadRows(ids: List<Long>) = ids.chunked(500).flatMap { readBatch(it) }

  private suspend fun readBatch(ids: List<Long>): List<SnapshotItem> {
    currentCoroutineContext().ensureActive()
    return try {
      dao.getSnapshotsByIds(ids)
    } catch (_: SQLiteBlobTooBigException) {
      // Split only failing batches. IDs arrive in package order, including duplicates.
      if (ids.size == 1) return listOf(readWideRow(ids.single()))
      val middle = ids.size / 2
      readBatch(ids.subList(0, middle)) + readBatch(ids.subList(middle, ids.size))
    }
  }

  private suspend fun readWideRow(id: Long): SnapshotItem {
    var remaining = MAX_ROW_CHARS
    suspend fun field(name: String): String? {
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
        }.also { remaining -= it.length }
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
      loadRows(dao.getComparisonKeys(timestamp).map { it.id })
    }
  }

  override suspend fun getSnapshots(timestamp: Long, packageNames: List<String>): List<SnapshotItem> {
    if (packageNames.isEmpty()) return emptyList()
    return runCatching {
      dao.getSnapshots(timestamp, packageNames)
    }.getOrElse { e ->
      if (e !is SQLiteBlobTooBigException) throw e
      // Preserve the first matching row used by capture for duplicate names.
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
      dao.getSnapshotId(timestamp, packageName)?.let { readWideRow(it) }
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
    const val MAX_ROW_CHARS = 8 * 1024 * 1024
    const val CHUNK_SIZE = 64 * 1024
    const val ARCHIVE_PAGE_SIZE = 64
  }
}
