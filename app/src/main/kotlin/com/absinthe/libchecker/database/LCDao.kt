package com.absinthe.libchecker.database

import android.database.sqlite.SQLiteBlobTooBigException
import androidx.room3.Dao
import androidx.room3.Delete
import androidx.room3.Embedded
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.RawQuery
import androidx.room3.RoomRawQuery
import androidx.room3.Transaction
import androidx.room3.Update
import androidx.room3.Upsert
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.database.entity.SnapshotDiffStoringItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.SnapshotPublication
import com.absinthe.libchecker.database.entity.SnapshotSummaryItem
import com.absinthe.libchecker.database.entity.SnapshotTimestampCount
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.app.feature.CURRENT_FEATURE_SCAN
import com.absinthe.libchecker.domain.app.feature.FeatureUpdate
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonKey
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotUpdatedApp
import kotlinx.coroutines.flow.Flow

// Leave room for the key columns and for text converted to UTF-16 by older framework cursors.
private const val DIFF_PROJECTION = "packageName, lastUpdatedTime, isArchived, inputKey, " +
  "CASE WHEN length(CAST(diffContent AS BLOB)) <= 131072 THEN diffContent ELSE '' END AS diffContent"

// Omit the generated ID and replace the timestamp. Keep the target and source columns identical.
private const val CAPTURE_COLUMNS = "packageName, label, versionName, versionCode, isArchived, installedTime, lastUpdatedTime, " +
  "isSystem, abi, targetApi, nativeLibs, services, activities, receivers, providers, permissions, metadata, " +
  "packageSize, compileSdk, minSdk, dexInfo, resourceInfo, resourcesSize, statsVersion, dexStatsAvailable, resourceStatsAvailable"

// SQLite row IDs are 64-bit even when a legacy SnapshotItem exposes an Int ID.
data class ArchiveRow(@Embedded val item: SnapshotItem, val archiveId: Long)

data class CaptureSummary(@Embedded val summary: SnapshotSummaryItem, val sourceId: Long, val hasPayload: Boolean)

data class ReferenceAppRow(@Embedded val item: LCItem, val labelSortKey: String, val sourceRowId: Long)

internal const val SNAPSHOT_TIMESTAMP_PAGE_QUERY = """
  SELECT t.timestamp, (SELECT COUNT(*) FROM snapshot_table s WHERE s.timeStamp = t.timestamp) AS count
  FROM timestamp_table t ORDER BY t.timestamp DESC LIMIT :limit OFFSET :offset
"""

// Imported rows receive fresh IDs. Keep the pre-existing row when identity fields match.
internal const val SNAPSHOT_ARCHIVE_DEDUP_QUERY = """
  DELETE FROM snapshot_table
  WHERE timeStamp IN (:timestamps) AND id NOT IN (
    SELECT MIN(id) FROM snapshot_table WHERE timeStamp IN (:timestamps)
    GROUP BY timeStamp, packageName, versionCode, isArchived, lastUpdatedTime, packageSize
  )
"""

@Dao
interface LCDao {
  @Transaction
  suspend fun snapshotTransaction(block: suspend () -> Unit) {
    block()
  }

  @Query("SELECT * FROM snapshot_publication WHERE slot = 0")
  suspend fun pendingPublication(): SnapshotPublication?

  @Upsert
  suspend fun recordPublication(publication: SnapshotPublication)

  @Query("DELETE FROM snapshot_publication WHERE slot = 0")
  suspend fun acknowledgePublication()

  @Query("SELECT EXISTS(SELECT 1 FROM timestamp_table WHERE timestamp = :timestamp) OR EXISTS(SELECT 1 FROM snapshot_table WHERE timeStamp = :timestamp)")
  suspend fun containsSnapshotTimestamp(timestamp: Long): Boolean

  @Query("SELECT EXISTS(SELECT 1 FROM timestamp_table WHERE timestamp = :timestamp) AND EXISTS(SELECT 1 FROM snapshot_table WHERE timeStamp = :timestamp)")
  suspend fun hasPopulatedSnapshot(timestamp: Long): Boolean

  @Query("SELECT COUNT(*) FROM timestamp_table")
  suspend fun getTimestampCount(): Int

  // Unlike containsSnapshotTimestamp this checks published nodes only, not orphan package rows.
  @Query("SELECT EXISTS(SELECT 1 FROM timestamp_table WHERE timestamp = :timestamp)")
  suspend fun hasTimestamp(timestamp: Long): Boolean

  @Query(SNAPSHOT_TIMESTAMP_PAGE_QUERY)
  suspend fun getTimestampPage(offset: Int, limit: Int): List<SnapshotTimestampCount>

  @Transaction
  suspend fun deleteSnapshot(timestamp: Long) {
    if (getTimeStamp(timestamp) == null) return
    deleteSnapshots(timestamp)
    deleteByTimeStamp(timestamp)
    deleteAllSnapshotDiffItems()
  }

  @Query(
    """
    DELETE FROM snapshot_table WHERE timeStamp IN (
      SELECT timestamp FROM timestamp_table WHERE :keep IS NULL OR timestamp != :keep
      ORDER BY timestamp DESC LIMIT -1 OFFSET :slots
    )
    """
  )
  suspend fun pruneRows(slots: Int, keep: Long?)

  @Query(
    """
    DELETE FROM timestamp_table WHERE timestamp IN (
      SELECT timestamp FROM timestamp_table WHERE :keep IS NULL OR timestamp != :keep
      ORDER BY timestamp DESC LIMIT -1 OFFSET :slots
    )
    """
  )
  suspend fun pruneNodes(slots: Int, keep: Long?): Int

  @Transaction
  suspend fun retainLatest(count: Int, keep: Long?) {
    require(count >= 0)
    require(keep == null || getTimeStamp(keep) != null)
    val slots = if (keep == null) count else (count - 1).coerceAtLeast(0)
    pruneRows(slots, keep)
    if (pruneNodes(slots, keep) > 0) deleteAllSnapshotDiffItems()
  }

  // Item Table
  @Query("SELECT * from item_table ORDER BY label ASC")
  fun getItemsFlow(): Flow<List<LCItem>>

  @Query("SELECT EXISTS(SELECT 1 FROM item_table)")
  suspend fun hasItems(): Boolean

  @Query("SELECT * from item_table ORDER BY label ASC")
  suspend fun getItems(): List<LCItem>

  @Query("SELECT * FROM item_table WHERE packageName IN (:names) ORDER BY label, rowid")
  suspend fun getReferenceItems(names: List<String>): List<LCItem>

  @Query("SELECT *, hex(label) AS labelSortKey, rowid AS sourceRowId FROM item_table WHERE packageName IN (:names)")
  suspend fun getReferenceRows(names: List<String>): List<ReferenceAppRow>

  @Transaction
  suspend fun getItemsByPackageNames(names: Set<String>): List<LCItem> {
    if (names.isEmpty()) return emptyList()
    if (names.size <= 900) return getReferenceItems(names.toList())
    // Merge in SQLite BINARY label order (including supplementary characters).
    // The full inventory scans in rowid order before the stable label sort.
    return names.chunked(900).flatMap { getReferenceRows(it) }
      .sortedWith(compareBy(ReferenceAppRow::labelSortKey, ReferenceAppRow::sourceRowId))
      .map { it.item }
  }

  @Query("SELECT packageName from item_table WHERE features = -1 OR (features & $CURRENT_FEATURE_SCAN) = 0")
  suspend fun getUninitializedFeaturePackageNames(): List<String>

  @Query("SELECT * from item_table WHERE packageName = :packageName")
  suspend fun getItem(packageName: String): LCItem?

  @Upsert
  suspend fun upsert(item: LCItem)

  @Transaction
  suspend fun replaceItems(items: List<LCItem>) {
    deleteAllItems()
    insert(items)
  }

  @Transaction
  suspend fun applyFullRefresh(added: List<LCItem>, removed: List<String>, updated: List<LCItem>) {
    insert(added)
    // The IN clause binds one parameter per package. Stay below Android SQLite's legacy limit.
    removed.chunked(900).forEach { deleteLCItemsByPackageNames(it) }
    updateLCItems(updated)
  }

  @Transaction
  suspend fun applyPackageChanges(items: List<LCItem>, removed: List<String>) {
    removed.forEach { deleteLCItemByPackageName(it) }
    items.forEach { upsert(it) }
  }

  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insert(list: List<LCItem>)

  @Update
  suspend fun updateLCItems(items: List<LCItem>)

  @Delete
  suspend fun delete(item: LCItem)

  @Query("DELETE FROM item_table WHERE packageName = :packageName")
  suspend fun deleteLCItemByPackageName(packageName: String)

  @Query("DELETE FROM item_table WHERE packageName IN (:packageNames)")
  suspend fun deleteLCItemsByPackageNames(packageNames: List<String>)

  @Query("DELETE FROM item_table")
  suspend fun deleteAllItems()

  // Partial scans can add evidence but must never erase existing positive bits.
  // Ignore work superseded by an install, package update or another complete scan.
  @Query(
    """UPDATE item_table SET features = CASE
      WHEN features = -1 OR :complete THEN :flags
      ELSE features | :flags END
      WHERE packageName = :packageName AND installedTime = :installedTime AND lastUpdatedTime = :lastUpdatedTime
      AND (features = -1 OR (features & $CURRENT_FEATURE_SCAN) = 0)"""
  )
  suspend fun updateFeatures(packageName: String, installedTime: Long, lastUpdatedTime: Long, flags: Int, complete: Boolean)

  @Transaction
  suspend fun updateFeatures(updates: List<FeatureUpdate>) {
    updates.forEach { updateFeatures(it.packageName, it.installedTime, it.lastUpdatedTime, it.storedFlags, it.complete) }
  }

  // Snapshot Table
  @Transaction
  @Query("SELECT * from snapshot_table ORDER BY packageName ASC")
  suspend fun getSnapshots(): List<SnapshotItem>

  @Query("SELECT id, packageName, timeStamp, label, versionName, versionCode, isArchived, installedTime, lastUpdatedTime, isSystem, abi, targetApi, packageSize, compileSdk, minSdk, dexInfo, resourceInfo, resourcesSize, statsVersion, dexStatsAvailable, resourceStatsAvailable from snapshot_table ORDER BY packageName ASC")
  suspend fun getSnapshotSummaries(): List<SnapshotSummaryItem>

  @Transaction
  @Query("SELECT * from snapshot_table WHERE timeStamp = :timestamp ORDER BY packageName ASC")
  suspend fun getSnapshots(timestamp: Long): List<SnapshotItem>

  @Query("SELECT id, packageName, versionCode, lastUpdatedTime, isArchived, packageSize FROM snapshot_table WHERE timeStamp = :timestamp ORDER BY packageName, id")
  suspend fun getComparisonKeys(timestamp: Long): List<SnapshotComparisonKey>

  // Full comparisons associate rows ordered by ascending id, so the last duplicate wins.
  @Query("SELECT id, packageName, versionCode, lastUpdatedTime, isArchived, packageSize FROM snapshot_table WHERE timeStamp = :timestamp AND packageName = :packageName ORDER BY id DESC LIMIT 1")
  suspend fun getComparisonKey(timestamp: Long, packageName: String): SnapshotComparisonKey?

  @Query("SELECT EXISTS(SELECT 1 FROM snapshot_table WHERE timeStamp = :timestamp)")
  suspend fun hasSnapshotRows(timestamp: Long): Boolean

  @Query("SELECT * FROM snapshot_table WHERE id IN (:ids) ORDER BY packageName, id")
  suspend fun getSnapshotsByIds(ids: List<Long>): List<SnapshotItem>

  // Even the regular summary includes potentially oversized DEX and resource JSON.
  @Query(
    """
    SELECT id, packageName, timeStamp, '' AS label, '' AS versionName, versionCode, isArchived, installedTime,
      lastUpdatedTime, isSystem, abi, targetApi, packageSize, compileSdk, minSdk,
      '' AS dexInfo, '' AS resourceInfo, resourcesSize, statsVersion, dexStatsAvailable, resourceStatsAvailable
    FROM snapshot_table WHERE id = :id
    """
  )
  suspend fun getSnapshotHeader(id: Long): SnapshotSummaryItem

  @Query(
    """
    SELECT CASE WHEN :start > 1 OR length(payload) <= :remaining THEN substr(payload, :start, :count) END
    FROM (SELECT CASE :field
      WHEN 'label' THEN label WHEN 'versionName' THEN versionName
      WHEN 'nativeLibs' THEN nativeLibs WHEN 'services' THEN services WHEN 'activities' THEN activities
      WHEN 'receivers' THEN receivers WHEN 'providers' THEN providers WHEN 'permissions' THEN permissions
      WHEN 'metadata' THEN metadata WHEN 'dexInfo' THEN dexInfo WHEN 'resourceInfo' THEN resourceInfo
    END AS payload FROM snapshot_table WHERE id = :id)
    """
  )
  suspend fun getSnapshotTextChunk(id: Long, field: String, start: Int, count: Int, remaining: Int): String?

  @Query("SELECT *, id AS archiveId FROM snapshot_table WHERE timeStamp = :timestamp ORDER BY packageName, id LIMIT :limit")
  suspend fun firstArchivePage(timestamp: Long, limit: Int): List<ArchiveRow>

  @Query(
    """
    SELECT *, id AS archiveId FROM snapshot_table
    WHERE timeStamp = :timestamp AND (packageName, id) > (:afterName, :afterId)
    ORDER BY packageName, id LIMIT :limit
    """
  )
  suspend fun nextArchivePage(timestamp: Long, afterName: String, afterId: Long, limit: Int): List<ArchiveRow>

  @Query("SELECT id, packageName, timeStamp, label, versionName, versionCode, isArchived, installedTime, lastUpdatedTime, isSystem, abi, targetApi, packageSize, compileSdk, minSdk, dexInfo, resourceInfo, resourcesSize, statsVersion, dexStatsAvailable, resourceStatsAvailable from snapshot_table WHERE timeStamp = :timestamp ORDER BY packageName ASC")
  suspend fun getSnapshotSummaries(timestamp: Long): List<SnapshotSummaryItem>

  // JSON "[]" is a complete result. Only missing payloads require a fresh scan.
  @Query(
    """
    SELECT id, packageName, timeStamp, label, versionName, versionCode, isArchived, installedTime, lastUpdatedTime,
      isSystem, abi, targetApi, packageSize, compileSdk, minSdk, dexInfo, resourceInfo, resourcesSize, statsVersion,
      dexStatsAvailable, resourceStatsAvailable, id AS sourceId,
      (nativeLibs != '' AND services != '' AND activities != '' AND receivers != ''
       AND providers != '' AND permissions != '' AND metadata != '') AS hasPayload
    FROM snapshot_table WHERE timeStamp = :timestamp ORDER BY packageName, id
    """
  )
  suspend fun getCaptureSummaries(timestamp: Long): List<CaptureSummary>

  @Query(
    "INSERT INTO snapshot_table (timeStamp, $CAPTURE_COLUMNS) " +
      "SELECT :timestamp, $CAPTURE_COLUMNS FROM snapshot_table WHERE timeStamp = :previous AND id IN (:sourceIds) ORDER BY id"
  )
  suspend fun copySnapshotRows(previous: Long, sourceIds: List<Long>, timestamp: Long)

  @Query("SELECT COUNT(*) FROM snapshot_table WHERE timeStamp = :timestamp")
  suspend fun snapshotRowCount(timestamp: Long): Int

  @Query("SELECT * from snapshot_table WHERE timeStamp = :timestamp AND packageName = :packageName ORDER BY packageName ASC")
  suspend fun getSnapshot(timestamp: Long, packageName: String): SnapshotItem?

  @Query("SELECT * FROM snapshot_table WHERE timeStamp = :timestamp AND packageName IN (:packageNames) ORDER BY packageName ASC, id ASC")
  suspend fun getSnapshots(timestamp: Long, packageNames: List<String>): List<SnapshotItem>

  @Query("SELECT id FROM snapshot_table WHERE timeStamp = :timestamp AND packageName = :packageName ORDER BY id LIMIT 1")
  suspend fun getSnapshotId(timestamp: Long, packageName: String): Long?

  @Query(
    """
    SELECT t.timestamp, (SELECT COUNT(*) FROM snapshot_table s WHERE s.timeStamp = t.timestamp) AS count
    FROM timestamp_table t WHERE t.timestamp > 0
    ORDER BY (t.timestamp = :requested) DESC, t.timestamp DESC LIMIT 1
    """
  )
  fun observeSnapshotTarget(requested: Long): Flow<SnapshotTimestampCount?>

  @Query("SELECT timeStamp AS timestamp, COUNT(*) AS count FROM snapshot_table GROUP BY timeStamp")
  suspend fun getSnapshotCountsByTimestamp(): List<SnapshotTimestampCount>

  @Query("SELECT lastUpdatedTime FROM snapshot_table WHERE timeStamp = :timestamp")
  suspend fun getSnapshotLastUpdatedTimes(timestamp: Long): List<Long>

  @RawQuery
  suspend fun getSnapshotUpdatedApps(query: RoomRawQuery): List<SnapshotUpdatedApp>

  @Upsert
  suspend fun insert(item: SnapshotItem)

  @Upsert
  suspend fun insertSnapshots(items: List<SnapshotItem>)

  @Update
  suspend fun update(item: SnapshotItem)

  @Update
  suspend fun update(items: List<SnapshotItem>)

  @Delete
  suspend fun delete(item: SnapshotItem)

  @Transaction
  @Query(SNAPSHOT_ARCHIVE_DEDUP_QUERY)
  suspend fun deleteDuplicateSnapshotItems(timestamps: List<Long>)

  @Transaction
  @Query("DELETE FROM snapshot_table")
  suspend fun deleteAllSnapshots()

  @Transaction
  @Query("DELETE FROM snapshot_table WHERE timeStamp = :timestamp")
  suspend fun deleteSnapshots(timestamp: Long)

  // TimeStamp Table
  @Upsert
  suspend fun insert(item: TimeStampItem)

  @Query("SELECT * from timestamp_table ORDER BY timestamp DESC")
  suspend fun getTimeStamps(): List<TimeStampItem>

  @Query("SELECT * from timestamp_table ORDER BY timestamp DESC")
  fun observeTimeStamps(): Flow<List<TimeStampItem>>

  @Query("SELECT * from timestamp_table WHERE timeStamp = :timestamp")
  suspend fun getTimeStamp(timestamp: Long): TimeStampItem?

  @Delete
  suspend fun delete(item: TimeStampItem)

  @Query("DELETE from timestamp_table WHERE timestamp = :timestamp")
  suspend fun deleteByTimeStamp(timestamp: Long)

  @Query("UPDATE timestamp_table SET topApps = :topApps WHERE timestamp = :timestamp AND topApps IS :expected")
  suspend fun updateRepresentativeApps(timestamp: Long, expected: String?, topApps: String?)

  // Track table
  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insert(item: TrackItem)

  @Delete
  suspend fun delete(item: TrackItem)

  @Query("SELECT * FROM track_table WHERE packageName = :packageName")
  suspend fun getTrackItem(packageName: String): TrackItem?

  @Query("SELECT * from track_table")
  suspend fun getTrackItems(): List<TrackItem>

  // Diff
  @Upsert
  suspend fun insertSnapshotDiff(item: SnapshotDiffStoringItem)

  @Upsert
  suspend fun insertSnapshotDiffs(items: List<SnapshotDiffStoringItem>)

  @Update
  suspend fun updateSnapshotDiff(item: SnapshotDiffStoringItem)

  @Query("DELETE FROM diff_table WHERE packageName = :packageName")
  suspend fun deleteSnapshotDiff(packageName: String)

  @Query("DELETE FROM diff_table")
  suspend fun deleteAllSnapshotDiffItems()

  @Query("SELECT $DIFF_PROJECTION FROM diff_table WHERE packageName = :packageName")
  suspend fun getInlineSnapshotDiff(packageName: String): SnapshotDiffStoringItem?

  @Transaction
  suspend fun getSnapshotDiff(packageName: String): SnapshotDiffStoringItem? = getInlineSnapshotDiff(packageName)?.let { expandDiffBody(it) }

  @Query("SELECT packageName FROM diff_table")
  suspend fun getDiffPackageNames(): List<String>

  @Query("DELETE FROM diff_table WHERE packageName IN (:names)")
  suspend fun deleteDiffPackages(names: List<String>)

  @Transaction
  suspend fun publishSnapshotDiffs(items: List<SnapshotDiffStoringItem>, installedPackages: Set<String>) {
    val obsolete = getDiffPackageNames().filterNot(installedPackages::contains)
    obsolete.chunked(500).forEach { deleteDiffPackages(it) }
    if (items.isNotEmpty()) insertSnapshotDiffs(items)
  }

  // Valid cached JSON is never empty. Project wide bodies separately so one large
  // diff cannot prevent a CursorWindow from delivering all the healthy rows.
  @Query("SELECT $DIFF_PROJECTION FROM diff_table WHERE inputKey != '' AND packageName IN (:names)")
  suspend fun getInlineSnapshotDiffs(names: List<String>): List<SnapshotDiffStoringItem>

  @Query("SELECT substr(diffContent, :start, :count) FROM diff_table WHERE packageName = :name")
  suspend fun getDiffTextChunk(name: String, start: Int, count: Int): String

  @Query("SELECT * FROM diff_table WHERE inputKey != '' AND packageName IN (:names)")
  suspend fun getFullSnapshotDiffs(names: List<String>): List<SnapshotDiffStoringItem>

  @Transaction
  @Query("SELECT * FROM diff_table WHERE inputKey != ''")
  suspend fun getAllSnapshotDiffs(): List<SnapshotDiffStoringItem>

  @Transaction
  suspend fun getSnapshotDiffs(names: List<String>): List<SnapshotDiffStoringItem> {
    // A full change set makes multiple indexed IN queries slower than one sequential
    // read. Only take this path if every cached package is actually a candidate.
    val batchSize = 500
    val selected = if (names.size > batchSize) {
      val requested = names.toHashSet()
      val cached = getDiffPackageNames()
      if (cached.isEmpty()) return emptyList()
      if (requested.containsAll(cached)) {
        try {
          return getAllSnapshotDiffs()
        } catch (_: SQLiteBlobTooBigException) {
          return cached.chunked(batchSize).flatMap { batch -> getInlineSnapshotDiffs(batch).map { expandDiffBody(it) } }
        }
      }
      cached.filter(requested::contains)
    } else {
      names
    }
    return selected.chunked(batchSize).flatMap { batch ->
      try {
        getFullSnapshotDiffs(batch)
      } catch (_: SQLiteBlobTooBigException) {
        getInlineSnapshotDiffs(batch).map { expandDiffBody(it) }
      }
    }
  }

  private suspend fun expandDiffBody(row: SnapshotDiffStoringItem): SnapshotDiffStoringItem {
    if (row.diffContent.isNotEmpty()) return row
    val body = buildString {
      var start = 1
      val chunkSize = 32 * 1024
      do {
        val chunk = getDiffTextChunk(row.packageName, start, chunkSize)
        append(chunk)
        // SQLite TEXT offsets count Unicode code points, not UTF-16 units.
        start += chunkSize
      } while (chunk.length >= chunkSize && chunk.codePointCount(0, chunk.length) == chunkSize)
    }
    return row.copy(diffContent = body)
  }
}
