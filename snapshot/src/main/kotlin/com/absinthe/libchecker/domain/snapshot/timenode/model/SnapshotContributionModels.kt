package com.absinthe.libchecker.domain.snapshot.timenode.model

import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

fun Long.toSnapshotDate(timeZone: TimeZone): LocalDate = Instant.fromEpochMilliseconds(this).toLocalDateTime(timeZone).date

data class SnapshotUpdatedAppItem(
  val packageName: String,
  val label: String,
  val previousSnapshotTimestamp: Long? = null,
  val currentSnapshotTimestamp: Long? = null
)

data class DayContribution(
  val date: LocalDate,
  val updateCount: Int = 0,
  val snapshotTimestamp: Long? = null,
  val snapshotColor: Int? = null,
  val isSnapshotDay: Boolean = false,
  val updatedApps: List<SnapshotUpdatedAppItem> = emptyList(),
  val previousSnapshotTimestamp: Long? = null,
  val currentSnapshotTimestamp: Long? = null
)

data class SnapshotContributionData(
  val days: Map<LocalDate, DayContribution>,
  val startDate: LocalDate,
  val endDate: LocalDate,
  val snapshotColors: Map<Long, Int>,
  val totalUpdates: Int
)
