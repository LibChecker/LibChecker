package com.absinthe.libchecker.domain.snapshot.timenode.usecase

import com.absinthe.libchecker.database.entity.SnapshotDiffStoringItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.SnapshotTimestampCount
import com.absinthe.libchecker.database.entity.SnapshotUpdatedApp
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.snapshot.SnapshotCaptureSource
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotUpdateInterval
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonKey
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotPalette
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ComputeSnapshotContributionsUseCaseTest {

  private val testZoneId = ZoneId.of("UTC")

  private class FakeSnapshotRepository(
    private val updatesByTimestamp: Map<Long, List<Long>> = emptyMap()
  ) : SnapshotRepository {
    val queriedTimestamps = mutableListOf<Long>()
    val batches = mutableListOf<Int>()
    var failedTimestamp: Long? = null
    var cancel = false
    override fun observeTarget(requested: Long): Flow<SnapshotTimestampCount?> = emptyFlow()
    override fun observeTimeStamps(): Flow<List<TimeStampItem>> = emptyFlow()
    override suspend fun getTimeStamps(): List<TimeStampItem> = emptyList()
    override suspend fun getTimeStamp(timestamp: Long): TimeStampItem? = null
    override suspend fun getSnapshotCountsByTimestamp(): Map<Long, Int> = emptyMap()
    override suspend fun getSnapshotLastUpdatedTimes(timestamp: Long): List<Long> {
      return updatesByTimestamp[timestamp].orEmpty()
    }
    override suspend fun getSnapshotUpdatedApps(intervals: List<SnapshotUpdateInterval>): List<SnapshotUpdatedApp> {
      batches.add(intervals.size)
      if (cancel) throw CancellationException()
      check(intervals.none { it.timestamp == failedTimestamp })
      return intervals.sortedBy { it.timestamp }.flatMap { (timestamp, fromInclusive, toInclusive) ->
        queriedTimestamps.add(timestamp)
        updatesByTimestamp[timestamp].orEmpty().mapIndexed { idx, time ->
          SnapshotUpdatedApp("pkg$idx", "App $idx", time, timestamp)
        }.filter { it.lastUpdatedTime in fromInclusive..toInclusive }
      }
    }
    override suspend fun getComparisonCandidates(oldTimestamp: Long, newTimestamp: Long, onlyPackage: String?) = null
    override suspend fun getComparisonKeys(timestamp: Long, onlyPackage: String?) = emptyMap<String, SnapshotComparisonKey>()
    override suspend fun getComparisonDetails(timestamp: Long, candidates: Map<String, SnapshotComparisonKey>, packageCount: Int?) = emptyList<SnapshotItem>()
    override suspend fun getSnapshots(timestamp: Long): List<SnapshotItem> = emptyList()
    override suspend fun forEachArchivePage(timestamp: Long, consume: (List<SnapshotItem>) -> Unit) = Unit
    override suspend fun getSnapshots(timestamp: Long, packageNames: List<String>): List<SnapshotItem> = emptyList()
    override suspend fun getCaptureSources(timestamp: Long) = emptyList<SnapshotCaptureSource>()
    override suspend fun copySnapshotRows(previous: Long, sourceIds: List<Long>, timestamp: Long) {}
    override suspend fun snapshotRowCount(timestamp: Long) = 0
    override suspend fun getSnapshotSummaries(timestamp: Long): List<SnapshotItem> = emptyList()
    override suspend fun getSnapshot(timestamp: Long, packageName: String): SnapshotItem? = null
    override suspend fun getSnapshotDiff(packageName: String): SnapshotDiffStoringItem? = null
    override suspend fun getSnapshotDiffs(names: List<String>): List<SnapshotDiffStoringItem> = emptyList()
    override suspend fun getTrackItems(): List<TrackItem> = emptyList()
    override suspend fun insertSnapshots(items: List<SnapshotItem>) {}
    override suspend fun insertTimeStamp(item: TimeStampItem) {}
    override suspend fun insertSnapshotDiff(item: SnapshotDiffStoringItem) {}
    override suspend fun publishSnapshotDiffs(items: List<SnapshotDiffStoringItem>, installedPackages: Set<String>) {}
    override suspend fun insertTrackItem(item: TrackItem) {}
    override suspend fun updateRepresentativeApps(item: TimeStampItem, expected: String?) {}
    override suspend fun deleteSnapshotsAndTimeStamp(timestamp: Long) {}
    override suspend fun deleteTrackItem(item: TrackItem) {}
    override suspend fun retainLatestSnapshots(count: Int, keep: Long?) {}
    override suspend fun recoverSelection(selection: SnapshotSelection) {}
    override suspend fun publish(selection: SnapshotSelection, write: suspend () -> Long?) = error("Unused")
    override suspend fun containsSnapshotTimestamp(timestamp: Long): Boolean = false
    override suspend fun deleteDuplicateSnapshotItems(timestamps: Set<Long>) {}
    override suspend fun deleteSnapshotDiff(packageName: String) {}
    override suspend fun deleteAllSnapshotDiffItems() {}
  }

  @Test
  fun `computes contributions across snapshots with correct colors and counts`() = runBlocking {
    val firstDay = LocalDate.now(testZoneId).minusDays(15)
    val nextDay = firstDay.plusDays(4)
    val middleDay = firstDay.plusDays(2)
    val t1 = firstDay.atTime(12, 0).atZone(testZoneId).toInstant().toEpochMilli()
    val t2 = nextDay.atTime(12, 0).atZone(testZoneId).toInstant().toEpochMilli()

    val u1 = middleDay.atTime(10, 0).atZone(testZoneId).toInstant().toEpochMilli()
    val u2 = middleDay.atTime(14, 0).atZone(testZoneId).toInstant().toEpochMilli()
    val u3 = nextDay.atTime(11, 0).atZone(testZoneId).toInstant().toEpochMilli()

    val repository = FakeSnapshotRepository(
      updatesByTimestamp = mapOf(
        t1 to emptyList(),
        t2 to listOf(u1, u2, u3)
      )
    )

    val useCase = ComputeSnapshotContributionsUseCase(repository)
    val timeStamps = listOf(
      TimeStampItem(t2, null, null),
      TimeStampItem(t1, null, null)
    )

    val result = useCase(timeStamps, TimeZone.getTimeZone(testZoneId))

    // Palette check
    val expectedColor1 = SnapshotPalette.getColor(0)
    val expectedColor2 = SnapshotPalette.getColor(1)
    assertEquals(expectedColor1, result.snapshotColors[t1])
    assertEquals(expectedColor2, result.snapshotColors[t2])

    val first = result.days[firstDay]
    assertNotNull(first)
    assertTrue(first!!.isSnapshotDay)
    assertEquals(t1, first.snapshotTimestamp)

    val middle = result.days[middleDay]
    assertNotNull(middle)
    assertEquals(2, middle!!.updateCount)
    assertEquals(t1, middle.snapshotTimestamp)
    assertEquals(expectedColor1, middle.snapshotColor)
    assertEquals(t1, middle.previousSnapshotTimestamp)
    assertEquals(t2, middle.currentSnapshotTimestamp)
    assertEquals(2, middle.updatedApps.size)
    assertEquals(t1, middle.updatedApps[0].previousSnapshotTimestamp)
    assertEquals(t2, middle.updatedApps[0].currentSnapshotTimestamp)
    assertEquals(t1, middle.updatedApps[1].previousSnapshotTimestamp)
    assertEquals(t2, middle.updatedApps[1].currentSnapshotTimestamp)

    val next = result.days[nextDay]
    assertNotNull(next)
    assertTrue(next!!.isSnapshotDay)
    assertEquals(1, next.updateCount)
    assertEquals(t2, next.snapshotTimestamp)
    assertEquals(expectedColor2, next.snapshotColor)
    assertEquals(1, next.updatedApps.size)
    assertEquals(t1, next.updatedApps[0].previousSnapshotTimestamp)
    assertEquals(t2, next.updatedApps[0].currentSnapshotTimestamp)
  }

  @Test
  fun `does not query snapshots whose updates cannot be in the displayed range`() = runBlocking {
    val today = LocalDate.now(testZoneId)
    val old = today.minusYears(2).atStartOfDay(testZoneId).toInstant().toEpochMilli()
    val recent = today.minusDays(2).atStartOfDay(testZoneId).toInstant().toEpochMilli()
    val repository = FakeSnapshotRepository()
    val result = ComputeSnapshotContributionsUseCase(repository)(
      listOf(TimeStampItem(old, null, null), TimeStampItem(recent, null, null)),
      TimeZone.getTimeZone(testZoneId)
    )
    assertTrue(result.days.isNotEmpty())
    assertEquals(listOf(recent), repository.queriedTimestamps)
  }

  @Test
  fun `first snapshot covers the entire local date across daylight saving transitions`() = runBlocking {
    val zone = ZoneId.of("America/New_York")
    for (day in listOf(LocalDate.of(2026, 3, 8), LocalDate.of(2026, 11, 1))) {
      val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
      val end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
      val noon = day.atTime(12, 0).atZone(zone).toInstant()
      val snapshot = noon.toEpochMilli()
      val repository = FakeSnapshotRepository(mapOf(snapshot to listOf(start - 1, start, end - 1, end)))
      val result = ComputeSnapshotContributionsUseCase(repository, clock = Clock.fixed(noon, zone))(
        listOf(TimeStampItem(snapshot, null, null)),
        TimeZone.getTimeZone(zone)
      )
      assertEquals(listOf("pkg1", "pkg2"), result.days.getValue(day).updatedApps.map { it.packageName })
      assertEquals(2, result.totalUpdates)
    }
  }

  @Test
  fun `same day updates keep the first matching comparison for each package`() = runBlocking {
    val day = LocalDate.now(testZoneId)
    val first = day.atStartOfDay(testZoneId).toInstant().toEpochMilli()
    val second = first + 1000
    val third = second + 1000
    val repository = FakeSnapshotRepository(mapOf(first to listOf(first), second to listOf(second), third to listOf(third)))
    val result = ComputeSnapshotContributionsUseCase(repository)(
      listOf(first, second, third).map { TimeStampItem(it, null, null) },
      TimeZone.getTimeZone(testZoneId)
    )
    val app = result.days.getValue(day).updatedApps.single()
    assertEquals(first, app.previousSnapshotTimestamp)
    assertEquals(second, app.currentSnapshotTimestamp)
    assertEquals(1, result.totalUpdates)
  }

  @Test(timeout = 5000)
  fun `extreme imported timestamps only populate the visible days`() = runBlocking {
    val repository = FakeSnapshotRepository()
    val result = ComputeSnapshotContributionsUseCase(repository)(
      listOf(TimeStampItem(Long.MIN_VALUE, null, null), TimeStampItem(Long.MAX_VALUE, null, null)),
      TimeZone.getTimeZone(testZoneId)
    )
    assertTrue(result.days.size in 120..126)
    assertEquals(result.startDate, result.days.keys.minOrNull())
    assertEquals(result.endDate, result.days.keys.maxOrNull())
    assertTrue(result.days.values.all { it.snapshotTimestamp == Long.MIN_VALUE })
    assertEquals(listOf(Long.MAX_VALUE), repository.queriedTimestamps)
  }

  @Test
  fun denseIntervalsUseBoundedBatchesAndIsolateFailuresWithoutRetryingCancellation() = runBlocking {
    val zone = TimeZone.getTimeZone(testZoneId)
    val start = LocalDate.now(testZoneId).atStartOfDay(testZoneId).toInstant().toEpochMilli()
    val nodes = List(241) { TimeStampItem(start + it, null, null) }
    val repository = FakeSnapshotRepository(nodes.associate { it.timestamp to listOf(it.timestamp) })
    val compute = ComputeSnapshotContributionsUseCase(repository)
    val healthy = compute(nodes.reversed(), zone)
    assertEquals(listOf(120, 120, 1), repository.batches)
    assertEquals(1, healthy.totalUpdates)
    assertEquals(start + 1, healthy.days.getValue(healthy.endDate).updatedApps.single().currentSnapshotTimestamp)
    repository.failedTimestamp = start + 1
    repository.queriedTimestamps.clear()
    val partial = compute(nodes, zone)
    assertEquals(240, repository.queriedTimestamps.size)
    assertEquals(start + 2, partial.days.getValue(partial.endDate).updatedApps.single().currentSnapshotTimestamp)
    repository.batches.clear()
    repository.cancel = true
    assertTrue(runCatching { compute(nodes, zone) }.exceptionOrNull() is CancellationException)
    assertEquals(listOf(120), repository.batches)
  }

  @Test
  fun `first snapshot day keeps an explicit missing baseline`() = runBlocking {
    val day = LocalDate.now(testZoneId).minusDays(1)
    val snapshot = day.atTime(12, 0).atZone(testZoneId).toInstant().toEpochMilli()
    val update = day.atTime(10, 0).atZone(testZoneId).toInstant().toEpochMilli()
    val result = ComputeSnapshotContributionsUseCase(FakeSnapshotRepository(mapOf(snapshot to listOf(update))))(
      listOf(TimeStampItem(snapshot, null, null)),
      TimeZone.getTimeZone(testZoneId)
    )
    val app = result.days.getValue(day).updatedApps.single()
    assertEquals(null, app.previousSnapshotTimestamp)
    assertEquals(snapshot, app.currentSnapshotTimestamp)
  }
}
