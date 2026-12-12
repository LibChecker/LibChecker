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
import com.absinthe.libchecker.utils.extensions.getAppName
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class ComputeSnapshotContributionsUseCase(
  private val snapshotRepository: SnapshotRepository,
  private val installedAppRepository: InstalledAppRepository? = null,
  private val clock: Clock = Clock.systemUTC()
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
    timeZone: TimeZone = TimeZone.getDefault()
  ): SnapshotContributionData = withContext(Dispatchers.Default) {
    val zoneId = timeZone.toZoneId()
    val today = LocalDate.now(clock.withZone(zoneId))
    val rawStartDate = today.minusDays(RECENT_DAYS_COUNT - 1L)
    val startDayOfWeek = rawStartDate.dayOfWeek.value
    val startDate = rawStartDate.minusDays((startDayOfWeek - 1).toLong())
    val endDate = today
    val firstVisibleMillis = startDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
    val lastVisibleMillis = endDate.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli() - 1

    if (timeStamps.isEmpty()) {
      val emptyDays = mutableMapOf<LocalDate, DayContribution>()
      var curr = startDate
      while (!curr.isAfter(endDate)) {
        emptyDays[curr] = DayContribution(curr, 0, null, null, false)
        curr = curr.plusDays(1)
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
    while (!iterDate.isAfter(endDate)) {
      dayContributions[iterDate] = MutableDayContribution(iterDate)
      iterDate = iterDate.plusDays(1)
    }

    // Mark snapshot creation days
    sortedTimeStamps.forEach { item ->
      val date = Instant.ofEpochMilli(item.timestamp).atZone(zoneId).toLocalDate()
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

      val intervalStartDate = Instant.ofEpochMilli(currentTimestamp).atZone(zoneId).toLocalDate()
      val intervalEndDate = if (i < sortedTimeStamps.size - 1) {
        val nextTimestamp = sortedTimeStamps[i + 1].timestamp
        val nextDate = Instant.ofEpochMilli(nextTimestamp).atZone(zoneId).toLocalDate()
        if (nextDate.isAfter(intervalStartDate)) {
          nextDate.minusDays(1)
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
      while (!currDate.isAfter(visibleEndDate)) {
        dayContributions[currDate]?.let { day ->
          day.snapshotTimestamp = currentTimestamp
          day.snapshotColor = color
          day.previousSnapshotTimestamp = prevTimestampForInterval
          day.currentSnapshotTimestamp = currTimestampForInterval
        }
        currDate = currDate.plusDays(1)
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
    val firstDate = Instant.ofEpochMilli(firstTimestamp).atZone(zoneId).toLocalDate()
    if (firstDate in startDate..endDate) {
      intervals.add(
        SnapshotUpdateInterval(
          firstTimestamp,
          firstDate.atStartOfDay(zoneId).toInstant().toEpochMilli(),
          firstDate.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli() - 1
        )
      )
    }

    fun addHistorical(app: SnapshotUpdatedApp) {
      val date = Instant.ofEpochMilli(app.lastUpdatedTime).atZone(zoneId).toLocalDate()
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
      val date = Instant.ofEpochMilli(pkg.lastUpdateTime).atZone(zoneId).toLocalDate()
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
