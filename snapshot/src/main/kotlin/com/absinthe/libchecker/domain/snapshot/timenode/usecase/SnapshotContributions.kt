package com.absinthe.libchecker.domain.snapshot.timenode.usecase

import com.absinthe.libchecker.domain.snapshot.SnapshotUpdateInterval
import com.absinthe.libchecker.domain.snapshot.timenode.model.DayContribution
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotContributionData
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotUpdatedApp
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotUpdatedAppItem
import com.absinthe.libchecker.domain.snapshot.timenode.model.toSnapshotDate
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/** Resolve a live label only when the update is visible and has not already been counted. */
fun interface InstalledUpdateSink {
  fun add(packageName: String, lastUpdatedTime: Long, label: () -> String)
}

object SnapshotContributions {
  const val RECENT_DAYS_COUNT = 120

  private data class MutableDayContribution(
    val date: LocalDate,
    var snapshotTimestamp: Long? = null,
    var snapshotColor: Int? = null,
    var isSnapshotDay: Boolean = false,
    val updatedApps: MutableMap<String, SnapshotUpdatedAppItem> = linkedMapOf(),
    var previousSnapshotTimestamp: Long? = null,
    var currentSnapshotTimestamp: Long? = null
  )

  suspend fun calculate(
    timeStamps: List<Long>,
    today: LocalDate,
    timeZone: TimeZone,
    colorForIndex: (Int) -> Int,
    readUpdates: suspend (List<SnapshotUpdateInterval>) -> List<SnapshotUpdatedApp>,
    visitInstalled: suspend (InstalledUpdateSink) -> Unit
  ): SnapshotContributionData {
    val rawStartDate = today.minus(RECENT_DAYS_COUNT - 1, DateTimeUnit.DAY)
    val startDate = rawStartDate.minus(rawStartDate.dayOfWeek.isoDayNumber - 1, DateTimeUnit.DAY)
    val endDate = today
    val firstVisibleMillis = startDate.atStartOfDayIn(timeZone).toEpochMilliseconds()
    val lastVisibleMillis = endDate.plus(1, DateTimeUnit.DAY).atStartOfDayIn(timeZone).toEpochMilliseconds() - 1

    if (timeStamps.isEmpty()) {
      val emptyDays = mutableMapOf<LocalDate, DayContribution>()
      var curr = startDate
      while (curr <= endDate) {
        emptyDays[curr] = DayContribution(curr, 0, null, null, false)
        curr = curr.plus(1, DateTimeUnit.DAY)
      }
      return SnapshotContributionData(
        days = emptyDays,
        startDate = startDate,
        endDate = endDate,
        snapshotColors = emptyMap(),
        totalUpdates = 0
      )
    }

    val sortedTimeStamps = timeStamps.sorted()
    val snapshotColors = sortedTimeStamps.mapIndexed { index, item ->
      item to colorForIndex(index)
    }.toMap()

    val dayContributions = mutableMapOf<LocalDate, MutableDayContribution>()

    // Initialize all dates in range
    var iterDate = startDate
    while (iterDate <= endDate) {
      dayContributions[iterDate] = MutableDayContribution(iterDate)
      iterDate = iterDate.plus(1, DateTimeUnit.DAY)
    }

    // Mark snapshot creation days
    sortedTimeStamps.forEach { item ->
      val date = item.toSnapshotDate(timeZone)
      dayContributions[date]?.let { day ->
        day.isSnapshotDay = true
        day.snapshotTimestamp = item
        day.snapshotColor = snapshotColors[item]
      }
    }

    // A snapshot owns the updates in (previous, current].
    val intervals = mutableListOf<SnapshotUpdateInterval>()
    val previousByTimestamp = mutableMapOf<Long, Long>()
    for (i in sortedTimeStamps.indices) {
      coroutineContext.ensureActive()
      val currentTimestamp = sortedTimeStamps[i]
      val color = snapshotColors[currentTimestamp]

      val intervalStartDate = currentTimestamp.toSnapshotDate(timeZone)
      val intervalEndDate = if (i < sortedTimeStamps.size - 1) {
        val nextTimestamp = sortedTimeStamps[i + 1]
        val nextDate = nextTimestamp.toSnapshotDate(timeZone)
        if (nextDate > intervalStartDate) {
          nextDate.minus(1, DateTimeUnit.DAY)
        } else {
          intervalStartDate
        }
      } else {
        endDate
      }

      val prevTimestampForInterval = currentTimestamp
      val currTimestampForInterval = if (i < sortedTimeStamps.size - 1) {
        sortedTimeStamps[i + 1]
      } else {
        null
      }

      var currDate = maxOf(intervalStartDate, startDate)
      val visibleEndDate = minOf(intervalEndDate, endDate)
      while (currDate <= visibleEndDate) {
        dayContributions[currDate]?.let { day ->
          day.snapshotTimestamp = currentTimestamp
          day.snapshotColor = color
          day.previousSnapshotTimestamp = prevTimestampForInterval
          day.currentSnapshotTimestamp = currTimestampForInterval
        }
        currDate = currDate.plus(1, DateTimeUnit.DAY)
      }

      if (currTimestampForInterval == null) break
      if (currTimestampForInterval < firstVisibleMillis || currentTimestamp >= lastVisibleMillis) continue
      intervals.add(
        SnapshotUpdateInterval(
          currTimestampForInterval,
          maxOf(currentTimestamp + 1, firstVisibleMillis),
          minOf(currTimestampForInterval, lastVisibleMillis)
        )
      )
      previousByTimestamp[currTimestampForInterval] = currentTimestamp
    }

    // Include the first local date in the same query, but merge it last. A
    // later interval or live update takes precedence over this fallback.
    val firstTimestamp = sortedTimeStamps.first()
    val firstDate = firstTimestamp.toSnapshotDate(timeZone)
    if (firstDate in startDate..endDate) {
      intervals.add(
        SnapshotUpdateInterval(
          firstTimestamp,
          firstDate.atStartOfDayIn(timeZone).toEpochMilliseconds(),
          firstDate.plus(1, DateTimeUnit.DAY).atStartOfDayIn(timeZone).toEpochMilliseconds() - 1
        )
      )
    }

    fun addHistorical(app: SnapshotUpdatedApp) {
      val date = app.lastUpdatedTime.toSnapshotDate(timeZone)
      dayContributions[date]?.updatedApps?.getOrPut(app.packageName) {
        SnapshotUpdatedAppItem(app.packageName, app.label, previousByTimestamp[app.timestamp], app.timestamp)
      }
    }

    val firstDayUpdates = mutableListOf<SnapshotUpdatedApp>()
    for (batch in intervals.chunked(120)) {
      for (app in readUpdates(batch)) {
        coroutineContext.ensureActive()
        if (app.timestamp == firstTimestamp) firstDayUpdates.add(app) else addHistorical(app)
      }
    }
    val latest = sortedTimeStamps.last()
    visitInstalled { packageName, lastUpdatedTime, label ->
      if (lastUpdatedTime > latest) {
        val date = lastUpdatedTime.toSnapshotDate(timeZone)
        dayContributions[date]?.updatedApps?.getOrPut(packageName) {
          SnapshotUpdatedAppItem(packageName, label(), latest)
        }
      }
    }
    for (app in firstDayUpdates) {
      coroutineContext.ensureActive()
      addHistorical(app)
    }

    var totalUpdates = 0
    val finalDays = dayContributions.mapValues { (_, mutable) ->
      totalUpdates += mutable.updatedApps.size
      DayContribution(
        date = mutable.date,
        updateCount = mutable.updatedApps.size,
        snapshotTimestamp = mutable.snapshotTimestamp,
        snapshotColor = mutable.snapshotColor,
        isSnapshotDay = mutable.isSnapshotDay,
        updatedApps = mutable.updatedApps.values.toList(),
        previousSnapshotTimestamp = mutable.previousSnapshotTimestamp,
        currentSnapshotTimestamp = mutable.currentSnapshotTimestamp
      )
    }

    return SnapshotContributionData(
      days = finalDays,
      startDate = startDate,
      endDate = endDate,
      snapshotColors = snapshotColors,
      totalUpdates = totalUpdates
    )
  }
}
