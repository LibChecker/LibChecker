package com.absinthe.libchecker.domain.snapshot.timenode.usecase

import com.absinthe.libchecker.app.SystemServices
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotUpdateInterval
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotContributionData
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotPalette
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotTimeNode
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotUpdatedApp
import com.absinthe.libchecker.utils.extensions.getAppName
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.todayIn

class ComputeSnapshotContributionsUseCase(
  private val snapshotRepository: SnapshotRepository,
  private val installedAppRepository: InstalledAppRepository? = null,
  private val clock: Clock = Clock.System
) {

  suspend operator fun invoke(
    timeStamps: List<SnapshotTimeNode>,
    timeZone: TimeZone = TimeZoneContext.System.currentTimeZone()
  ): SnapshotContributionData = withContext(Dispatchers.Default) {
    val today = clock.todayIn(timeZone)
    SnapshotContributions.calculate(
      timeStamps = timeStamps.map(SnapshotTimeNode::timestamp),
      today = today,
      timeZone = timeZone,
      colorForIndex = { SnapshotPalette.getColor(it) },
      readUpdates = ::readUpdates
    ) { updates ->
      val installedApps = runCatching {
        installedAppRepository?.getApplicationList()
      }.getOrElseRecoverable { null }.orEmpty()
      for (pkg in installedApps) {
        ensureActive()
        updates.add(pkg.packageName, pkg.lastUpdateTime) {
          pkg.getAppName(SystemServices.packageManager) ?: pkg.packageName
        }
      }
    }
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
}
