package com.absinthe.libchecker.domain.snapshot.timenode.usecase

import com.absinthe.libchecker.app.SystemServices
import com.absinthe.libchecker.database.entity.SnapshotUpdatedApp
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotUpdateInterval
import com.absinthe.libchecker.domain.snapshot.timenode.model.DayContribution
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotContributionData
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotPalette
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotUpdatedAppItem
import com.absinthe.libchecker.domain.snapshot.timenode.model.toSnapshotDate
import com.absinthe.libchecker.utils.extensions.getAppName
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.todayIn

class ComputeSnapshotContributionsUseCase(
  private val snapshotRepository: SnapshotRepository,
  private val installedAppRepository: InstalledAppRepository? = null,
  private val clock: Clock = Clock.System
) {

  private data class MutableDayContribution(
    val date: LocalDate,
    var snapshotTimestamp: Long? = null,
    var snapshotColor: Int? = null,
    var isSnapshotDay: Boolean = false,
    val updatedApps: MutableMap<String, SnapshotUpdatedAppItem> = linkedMapOf(),
    var previousSnapshotTimestamp: Long? = null,
    var currentSnapshotTimestamp: Long? = null
  )

  suspend operator fun invoke(
    timeStamps: List<TimeStampItem>,
    timeZone: TimeZone = TimeZoneContext.System.currentTimeZone()
  ): SnapshotContributionData = withContext(Dispatchers.Default) {
    val today = clock.todayIn(timeZone)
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
      return@withContext SnapshotContributionData(
        days = emptyDays,
        startDate = startDate,
        endDate = endDate,
        snapshotColors = emptyMap(),
        totalUpdates = 0
      )
    }

    val sortedTimeStamps = timeStamps.sortedBy { it.timestamp }
    val snapshotColors = sortedTimeStamps.mapIndexed { index, item ->
      item.timestamp to SnapshotPalette.getColor(index)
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
      val date = item.timestamp.toSnapshotDate(timeZone)
      dayContributions[date]?.let { day ->
        day.isSnapshotDay = true
        day.snapshotTimestamp = item.timestamp
        day.snapshotColor = snapshotColors[item.timestamp]
      }
    }

    // A snapshot owns the updates in (previous, current].
    val intervals = mutableListOf<SnapshotUpdateInterval>()
    val previousByTimestamp = mutableMapOf<Long, Long>()
    for (i in sortedTimeStamps.indices) {
      coroutineContext.ensureActive()
      val current = sortedTimeStamps[i]
      val currentTimestamp = current.timestamp
      val color = snapshotColors[currentTimestamp]

      val intervalStartDate = currentTimestamp.toSnapshotDate(timeZone)
      val intervalEndDate = if (i < sortedTimeStamps.size - 1) {
        val nextTimestamp = sortedTimeStamps[i + 1].timestamp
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
        sortedTimeStamps[i + 1].timestamp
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
    val firstTimestamp = sortedTimeStamps.first().timestamp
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
        ensureActive()
        if (app.timestamp == firstTimestamp) firstDayUpdates.add(app) else addHistorical(app)
      }
    }
    val latest = sortedTimeStamps.last().timestamp
    val installedApps = runCatching {
      installedAppRepository?.getApplicationList()
    }.getOrElseRecoverable { null }.orEmpty()
    for (pkg in installedApps) {
      ensureActive()
      if (pkg.lastUpdateTime <= latest) continue
      val date = pkg.lastUpdateTime.toSnapshotDate(timeZone)
      dayContributions[date]?.updatedApps?.getOrPut(pkg.packageName) {
        val label = pkg.getAppName(SystemServices.packageManager) ?: pkg.packageName
        SnapshotUpdatedAppItem(pkg.packageName, label, latest)
      }
    }
    for (app in firstDayUpdates) {
      ensureActive()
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

    SnapshotContributionData(
      days = finalDays,
      startDate = startDate,
      endDate = endDate,
      snapshotColors = snapshotColors,
      totalUpdates = totalUpdates
    )
  }

  // A bad interval must not blank out healthy neighbors. Only failing batches
  // are split, preserving chronological order and cancellation.
  private suspend fun readUpdates(batch: List<SnapshotUpdateInterval>): List<SnapshotUpdatedApp> {
    currentCoroutineContext().ensureActive()
    return runCatching {
      snapshotRepository.getSnapshotUpdatedApps(batch)
    }.getOrElseRecoverable {
      if (batch.size == 1) return emptyList()
      val middle = batch.size / 2
      readUpdates(batch.subList(0, middle)) + readUpdates(batch.subList(middle, batch.size))
    }
  }

  companion object {
    const val RECENT_DAYS_COUNT = 120
  }
}
