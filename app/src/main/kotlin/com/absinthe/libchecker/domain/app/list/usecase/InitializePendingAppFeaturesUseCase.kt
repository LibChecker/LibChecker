package com.absinthe.libchecker.domain.app.list.usecase

import android.content.pm.PackageManager
import com.absinthe.libchecker.domain.app.feature.FeatureUpdate
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.scanFeatures
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber

class InitializePendingAppFeaturesUseCase(
  private val appListRepository: AppListRepository,
  private val installedAppRepository: InstalledAppRepository
) {

  private data class FailedScan(val installed: Long, val updated: Long, val retryAfter: TimeMark)

  private val failures = mutableMapOf<String, FailedScan>()

  suspend operator fun invoke(batchSize: Int = DEFAULT_BATCH_SIZE) {
    require(batchSize > 0)
    val context = currentCoroutineContext()
    val pendingPackages = appListRepository.getUninitializedFeaturePackageNames()
    failures.keys.retainAll(pendingPackages.toSet())
    val updates = ArrayList<FeatureUpdate>(batchSize)

    suspend fun flushFeatures() {
      context.ensureActive()
      if (updates.isEmpty()) {
        return
      }
      appListRepository.updateFeatures(updates.toList())
      for (update in updates) {
        if (!update.needsRetry) {
          failures.remove(update.packageName)
        } else {
          // Allow one retry on the next sync, then throttle repeatedly unreadable archives.
          val now = TimeSource.Monotonic.markNow()
          val previous = failures[update.packageName]
          val repeated = previous?.installed == update.installedTime && previous.updated == update.lastUpdatedTime
          failures[update.packageName] = FailedScan(update.installedTime, update.lastUpdatedTime, if (repeated) now + 30.minutes else now)
        }
      }
      updates.clear()
    }

    pendingPackages.forEach { packageName ->
      context.ensureActive()
      runCatching {
        val packageInfo = installedAppRepository.getPackageInfo(packageName, PackageManager.GET_META_DATA)
          ?: return@runCatching
        val failure = failures[packageName]
        if (failure != null && failure.installed == packageInfo.firstInstallTime &&
          failure.updated == packageInfo.lastUpdateTime && failure.retryAfter.hasNotPassedNow()
        ) {
          return@runCatching
        }
        updates.add(packageInfo.scanFeatures { context.ensureActive() })
        if (updates.size >= batchSize) {
          flushFeatures()
        }
      }.onFailure { e ->
        if (e is CancellationException) throw e
        Timber.w(e)
      }
    }
    flushFeatures()
  }

  private companion object {
    const val DEFAULT_BATCH_SIZE = 32
  }
}
