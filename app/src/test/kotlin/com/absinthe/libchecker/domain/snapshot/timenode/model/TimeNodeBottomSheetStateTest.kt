package com.absinthe.libchecker.domain.snapshot.timenode.model

import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotTimeNodeListData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext

class TimeNodeBottomSheetStateTest {

  @Test
  fun `selection uses the requested zone across midnight DST and leap days`() {
    val state = TimeNodeBottomSheetState("Snapshots", TimeNodeHeaderState.AutoRemove(-1))
    val cases = listOf(
      Triple("2024-03-01T00:30:00Z", "America/Los_Angeles", LocalDate(2024, 2, 29)),
      Triple("2024-03-01T00:30:00Z", "Asia/Shanghai", LocalDate(2024, 3, 1)),
      Triple("2024-03-10T07:59:59Z", "America/Los_Angeles", LocalDate(2024, 3, 9)),
      Triple("2024-03-10T10:00:00Z", "America/Los_Angeles", LocalDate(2024, 3, 10)),
      Triple("2024-11-03T08:30:00Z", "America/Los_Angeles", LocalDate(2024, 11, 3)),
      Triple("2024-11-03T09:30:00Z", "America/Los_Angeles", LocalDate(2024, 11, 3))
    )
    cases.forEach { (instant, zone, expected) ->
      val result = state.withSelectedTimestamp(Instant.parse(instant).toEpochMilliseconds(), TimeZoneContext.System.get(zone))
      assertEquals(expected, result.selectedDate, message = "$instant / $zone")
    }
  }

  @Test
  fun `list and auto remove updates preserve the rest of the sheet state`() {
    val initial = TimeNodeBottomSheetState(
      title = "Snapshots",
      header = TimeNodeHeaderState.AutoRemove(threshold = -1)
    )
    val listData = SnapshotTimeNodeListData(
      items = listOf(
        SnapshotTimeNodeItem(
          timestamp = 123L,
          timestampText = "Snapshot 123",
          description = "Snapshot 123",
          topAppPackageNames = listOf("sample.package")
        )
      ),
      packageIconSources = emptyMap()
    )

    val loaded = initial.withListData(listData)
    val autoRemoveEnabled = loaded.withAutoRemoveThreshold(threshold = 5)

    assertSame(listData, loaded.listData)
    assertEquals("Snapshots", autoRemoveEnabled.title)
    assertEquals(TimeNodeHeaderState.AutoRemove(threshold = 5), autoRemoveEnabled.header)
    assertSame(listData, autoRemoveEnabled.listData)

    val removed = autoRemoveEnabled.removeItemAt(position = 0)
    assertEquals(emptyList<SnapshotTimeNodeItem>(), removed.listData.items)
    assertSame(listData.packageIconSources, removed.listData.packageIconSources)
    assertSame(removed, removed.removeItemAt(position = 0))
  }

  @Test
  fun `auto remove threshold does not mutate comparison header`() {
    val state = TimeNodeBottomSheetState(
      title = "Compare",
      header = TimeNodeHeaderState.AddApk(isLeft = true)
    )

    assertSame(state, state.withAutoRemoveThreshold(threshold = 3))
  }

  @Test
  fun `withSelectedTile switches selectedDate to clicked tile without mutating selected snapshot or list selection`() {
    val initial = TimeNodeBottomSheetState(
      title = "Snapshots",
      header = TimeNodeHeaderState.AutoRemove(threshold = -1),
      listData = SnapshotTimeNodeListData(
        items = listOf(
          SnapshotTimeNodeItem(
            timestamp = 500L,
            timestampText = "Snapshot 500",
            description = "Snapshot 500",
            topAppPackageNames = emptyList(),
            isSelected = true
          ),
          SnapshotTimeNodeItem(
            timestamp = 1000L,
            timestampText = "Snapshot 1000",
            description = "Snapshot 1000",
            topAppPackageNames = emptyList(),
            isSelected = false
          )
        ),
        packageIconSources = emptyMap()
      ),
      selectedTimestamp = 500L,
      selectedDate = LocalDate(2026, 9, 1)
    )

    val nonSnapshotDayTile = DayContribution(
      date = LocalDate(2026, 9, 5),
      updateCount = 3,
      snapshotTimestamp = 1000L,
      isSnapshotDay = false
    )

    val tileSelected = initial.withSelectedTile(nonSnapshotDayTile)
    assertEquals(LocalDate(2026, 9, 5), tileSelected.selectedDate)
    assertEquals(500L, tileSelected.selectedTimestamp)
    assertEquals(true, tileSelected.listData.items[0].isSelected)
    assertEquals(false, tileSelected.listData.items[1].isSelected)

    val unassociatedTile = DayContribution(
      date = LocalDate(2026, 8, 1),
      updateCount = 0,
      snapshotTimestamp = null,
      isSnapshotDay = false
    )

    val unassociatedSelected = tileSelected.withSelectedTile(unassociatedTile)
    assertEquals(LocalDate(2026, 8, 1), unassociatedSelected.selectedDate)
    assertEquals(500L, unassociatedSelected.selectedTimestamp)
    assertEquals(true, unassociatedSelected.listData.items[0].isSelected)
    assertEquals(false, unassociatedSelected.listData.items[1].isSelected)
  }

  @Test
  fun `withSelectedTimestamp updates selectedDate to the matching date`() {
    val zone = TimeZone.UTC
    val state = TimeNodeBottomSheetState(
      title = "Snapshots",
      header = TimeNodeHeaderState.AutoRemove(threshold = -1),
      listData = SnapshotTimeNodeListData(
        items = listOf(
          SnapshotTimeNodeItem(
            timestamp = 1725148800000L, // 2024-09-01T00:00:00Z
            timestampText = "Snapshot",
            description = "Snapshot",
            topAppPackageNames = emptyList()
          )
        ),
        packageIconSources = emptyMap()
      )
    )

    val updated = state.withSelectedTimestamp(1725148800000L, zone)
    assertEquals(1725148800000L, updated.selectedTimestamp)
    assertEquals(LocalDate(2024, 9, 1), updated.selectedDate)
    assertEquals(true, updated.listData.items.first().isSelected)
  }

  @Test
  fun `removing a snapshot clears stale contributions and selects a remaining snapshot`() {
    val date = LocalDate(2026, 9, 1)
    val state = TimeNodeBottomSheetState(
      title = "Snapshots",
      header = TimeNodeHeaderState.AutoRemove(-1),
      listData = SnapshotTimeNodeListData(
        items = listOf(2000L, 1000L).map {
          SnapshotTimeNodeItem(it, "Snapshot", "Snapshot", emptyList(), isSelected = it == 2000L)
        },
        packageIconSources = emptyMap()
      ),
      contributionData = SnapshotContributionData(
        days = mapOf(date to DayContribution(date, snapshotTimestamp = 2000L)),
        startDate = date,
        endDate = date,
        snapshotColors = emptyMap(),
        totalUpdates = 0
      ),
      selectedTimestamp = 2000L,
      selectedDate = date
    )

    val remaining = state.removeItemAt(0)
    assertNull(remaining.contributionData)
    assertEquals(1000L, remaining.selectedTimestamp)
    assertEquals(true, remaining.listData.items.single().isSelected)
    val empty = remaining.removeItemAt(0)
    assertNull(empty.selectedTimestamp)
    assertNull(empty.selectedDate)
  }
}
