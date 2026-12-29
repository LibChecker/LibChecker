package com.absinthe.libchecker.snapshot

import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotUpdatedApp
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotUpdatedAppItem
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.SnapshotContributions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

class SnapshotContributionsTest {
  @Test fun sameDayHistoryWinsOverLiveUpdatesAndFirstDayFallbackComesLast() = runBlocking {
    val today = LocalDate(1970, 1, 1)
    val data = SnapshotContributions.calculate(
      timeStamps = listOf(200L, 100L),
      today = today,
      timeZone = TimeZone.UTC,
      colorForIndex = { it },
      readUpdates = {
        listOf(
          SnapshotUpdatedApp("live", "Original", 50, 100),
          SnapshotUpdatedApp("first", "First", 100, 100),
          SnapshotUpdatedApp("history", "History", 200, 200)
        )
      }
    ) { updates ->
      updates.add("history", 300) { error("Already counted") }
      updates.add("stale", 200) { error("Not newer than the last snapshot") }
      updates.add("live", 300) { "Live" }
      updates.add("live", 400) { error("Duplicate") }
    }

    val day = data.days.getValue(today)
    assertEquals(200L, day.snapshotTimestamp)
    assertEquals(1, day.snapshotColor)
    assertEquals(3, data.totalUpdates)
    assertEquals(
      listOf(
        SnapshotUpdatedAppItem("history", "History", 100, 200),
        SnapshotUpdatedAppItem("live", "Live", 200),
        SnapshotUpdatedAppItem("first", "First", null, 100)
      ),
      day.updatedApps
    )
  }
}
