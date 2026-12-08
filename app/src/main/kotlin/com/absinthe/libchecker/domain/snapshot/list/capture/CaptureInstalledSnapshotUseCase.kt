package com.absinthe.libchecker.domain.snapshot.list.capture

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDropTarget
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.RefreshSnapshotRepresentativeAppsUseCase
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.dex.DexStatsCollector
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.getAppName
import com.absinthe.libchecker.utils.extensions.getCompileSdkVersion
import com.absinthe.libchecker.utils.extensions.getPackageSize
import com.absinthe.libchecker.utils.extensions.getPermissionsList
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import com.absinthe.libchecker.utils.toJson
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class CaptureInstalledSnapshotUseCase(
  private val packageManager: PackageManager,
  private val snapshotRepository: SnapshotRepository,
  private val installedAppRepository: InstalledAppRepository,
  private val snapshotSelection: SnapshotSelection,
  private val snapshotSettingsRepository: SnapshotSettingsRepository,
  private val refreshSnapshotRepresentativeApps: RefreshSnapshotRepresentativeAppsUseCase,
  private val baseline: SnapshotCaptureBaseline,
  private val openStage: () -> SnapshotCaptureStage
) {

  suspend operator fun invoke(
    request: Request,
    onCommitted: (Long) -> Unit = {},
    onProgress: suspend (Progress) -> Unit
  ): Result = baseline.capture(request.timestamp) { previous ->
    snapshotRepository.recoverSelection(snapshotSelection)
    openStage().use { stage -> capture(request, previous, stage, onCommitted, onProgress) }
  }

  private suspend fun capture(
    request: Request,
    previousLocalTimestamp: Long?,
    stage: SnapshotCaptureStage,
    onCommitted: (Long) -> Unit,
    onProgress: suspend (Progress) -> Unit
  ): Result {
    val timestamp = request.timestamp
    require(timestamp > 0)
    check(!snapshotRepository.containsSnapshotTimestamp(timestamp)) { "Snapshot timestamp already exists" }
    val summaries = mutableListOf<SnapshotItem>()

    val total = request.appList.size
    val snapshotItems = mutableListOf<SnapshotItem>()
    val currentSnapshotTimestamp = snapshotSelection.getCurrentTimestamp()
    var count = 0
    var lastProgress = 0

    for (packages in request.appList.chunked(BATCH_SIZE)) {
      currentCoroutineContext().ensureActive()
      val previousByPackage = if (currentSnapshotTimestamp == 0L || currentSnapshotTimestamp != previousLocalTimestamp) {
        emptyMap()
      } else {
        snapshotRepository.getSnapshots(
          currentSnapshotTimestamp,
          packages.filter { it.applicationInfo != null }.map { it.packageName }.distinct()
        ).asReversed().associateBy { it.packageName }
      }
      for (packageInfo in packages) {
        currentCoroutineContext().ensureActive()
        if (packageInfo.applicationInfo == null) {
          continue
        }

        val previousSnapshotItem = previousByPackage[packageInfo.packageName]
        val snapshotItem = previousSnapshotItem
          ?.takeIf { it.isReusableForCapture(packageInfo) }
          ?.copy()
          ?.also {
            it.id = null
            it.timeStamp = timestamp
          }
          ?: buildInstalledSnapshotItem(packageInfo, timestamp)
        if (snapshotItem != null) {
          snapshotItems.add(snapshotItem)
          // Match the summary projection used when rebuilding representative apps.
          summaries.add(
            snapshotItem.copy(
              nativeLibs = "",
              services = "",
              activities = "",
              receivers = "",
              providers = "",
              permissions = "",
              metadata = ""
            )
          )
        }

        count++
        val currentProgress = if (total == 0) 0 else count * 100 / total
        if (currentProgress > lastProgress) {
          lastProgress = currentProgress
          onProgress(Progress(count, total, currentProgress))
        }

        if (snapshotItems.size >= BATCH_SIZE) {
          stage.append(snapshotItems)
          snapshotItems.clear()
        }
      }
    }

    stage.append(snapshotItems)
    val threshold = snapshotSettingsRepository.autoRemoveThreshold
    check(summaries.isNotEmpty() || (request.dropPrevious == null && threshold <= 0)) {
      "Refusing to replace snapshot history with an empty scan"
    }
    val topApps = refreshSnapshotRepresentativeApps.forCapture(summaries.sortedBy { it.packageName }, currentSnapshotTimestamp)
    val node = TimeStampItem(timestamp, topApps, request.systemProps.toJson())
    SnapshotDiffCache.exclusive {
      var readyToCommit = false
      runCatching {
        snapshotRepository.publish(snapshotSelection) {
          check(!snapshotRepository.containsSnapshotTimestamp(timestamp)) { "Snapshot timestamp already exists" }
          stage.publish(BATCH_SIZE, snapshotRepository::insertSnapshots)
          snapshotRepository.insertTimeStamp(node)
          if (
            currentSnapshotTimestamp > 0L &&
            snapshotSelection.getCurrentTimestamp() == currentSnapshotTimestamp &&
            SnapshotWrites.isCurrent(request.dropPrevious, currentSnapshotTimestamp)
          ) {
            snapshotRepository.deleteSnapshotsAndTimeStamp(currentSnapshotTimestamp)
          }
          if (threshold > 0) snapshotRepository.retainLatestSnapshots(threshold, keep = timestamp)
          readyToCommit = true
          timestamp
        }
      }.getOrElse { failure ->
        if (failure !is Exception) throw failure
        // Room can commit before cancellation or selection recovery fails. The timestamp
        // was absent inside this transaction and SnapshotWrites still excludes other writers.
        if (readyToCommit) {
          withContext(NonCancellable) {
            if (snapshotRepository.containsSnapshotTimestamp(timestamp)) onCommitted(timestamp)
          }
        }
        throw failure
      }
      onCommitted(timestamp)
    }
    return Result(
      timestamp = timestamp,
      processedCount = count,
      total = total
    )
  }

  private fun buildInstalledSnapshotItem(
    packageInfo: PackageInfo,
    timestamp: Long
  ): SnapshotItem? {
    val applicationInfo = packageInfo.applicationInfo ?: return null
    val isArchived = packageInfo.isArchivedPackage()
    val activitiesPi = if (isArchived) {
      packageInfo
    } else {
      installedAppRepository.getPackageInfo(
        packageInfo.packageName,
        PackageManager.GET_ACTIVITIES
      ) ?: return null
    }
    val othersPi = if (isArchived) {
      packageInfo
    } else {
      installedAppRepository.getPackageInfo(
        packageInfo.packageName,
        PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or
          PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS or
          PackageManager.GET_META_DATA
      ) ?: return null
    }
    val abi = NativeLibraryAnalyzer.getAbi(packageInfo)
    if (abi == Constants.ERROR) {
      return null
    }

    val dexStats = DexStatsCollector.collect(packageInfo)
    return SnapshotItem(
      id = null,
      packageName = packageInfo.packageName,
      timeStamp = timestamp,
      label = packageInfo.getAppName(packageManager).toString(),
      versionName = packageInfo.versionName.orEmpty(),
      versionCode = packageInfo.getVersionCode(),
      isArchived = isArchived,
      installedTime = packageInfo.firstInstallTime,
      lastUpdatedTime = packageInfo.lastUpdateTime,
      isSystem = (applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) > 0,
      abi = abi.toShort(),
      targetApi = applicationInfo.targetSdkVersion.toShort(),
      nativeLibs = NativeLibraryAnalyzer.getNativeDirLibs(packageInfo).toJson().orEmpty(),
      services = PackageUtils.getComponentStringList(othersPi, SERVICE, false)
        .toJson().orEmpty(),
      activities = PackageUtils.getComponentStringList(activitiesPi, ACTIVITY, false)
        .toJson().orEmpty(),
      receivers = PackageUtils.getComponentStringList(othersPi, RECEIVER, false)
        .toJson().orEmpty(),
      providers = PackageUtils.getComponentStringList(othersPi, PROVIDER, false)
        .toJson().orEmpty(),
      permissions = othersPi.getPermissionsList().toJson().orEmpty(),
      metadata = PackageUtils.getMetaDataItems(othersPi).toJson().orEmpty(),
      packageSize = packageInfo.getPackageSize(true),
      compileSdk = packageInfo.getCompileSdkVersion().toShort(),
      minSdk = applicationInfo.minSdkVersion.toShort(),
      dexInfo = dexStats.entries.toJson().orEmpty(),
      resourceInfo = dexStats.resourceEntries.toJson().orEmpty(),
      resourcesSize = dexStats.resourcesSize,
      statsVersion = SnapshotItem.CURRENT_STATS_VERSION,
      dexStatsAvailable = dexStats.isDexComplete,
      resourceStatsAvailable = dexStats.isResourceComplete
    )
  }

  data class Request(
    val appList: List<PackageInfo>,
    val dropPrevious: SnapshotDropTarget?,
    val systemProps: Map<String, String>,
    val timestamp: Long = System.currentTimeMillis()
  )

  data class Progress(
    val count: Int,
    val total: Int,
    val percent: Int
  )

  data class Result(
    val timestamp: Long,
    val processedCount: Int,
    val total: Int
  )

  private companion object {
    const val BATCH_SIZE = 50
  }
}

internal fun SnapshotItem.isReusableForCapture(packageInfo: PackageInfo): Boolean {
  // Summary fallback uses empty strings. A complete capture stores even empty lists as JSON.
  if (activities.isEmpty() && services.isEmpty() && providers.isEmpty() && receivers.isEmpty() &&
    nativeLibs.isEmpty() && permissions.isEmpty() && metadata.isEmpty()
  ) {
    return false
  }
  return versionCode == packageInfo.getVersionCode() &&
    isArchived == packageInfo.isArchivedPackage() &&
    installedTime == packageInfo.firstInstallTime &&
    lastUpdatedTime == packageInfo.lastUpdateTime &&
    packageSize == packageInfo.getPackageSize(true) &&
    (
      packageInfo.isArchivedPackage() ||
        (
          statsVersion == SnapshotItem.CURRENT_STATS_VERSION &&
            dexStatsAvailable &&
            resourceStatsAvailable
          )
      )
}
