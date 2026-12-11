package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.database.entity.SnapshotDiffStoringItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotItemFactory
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.getPackageSize
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import com.absinthe.libchecker.utils.fromJson
import com.absinthe.libchecker.utils.toJson
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber

class CompareSnapshotWithInstalledAppsUseCase(
  private val packageManager: PackageManager,
  private val installedAppRepository: InstalledAppRepository,
  private val snapshotItemFactory: SnapshotItemFactory,
  private val compareSnapshotItems: CompareSnapshotItemsUseCase
) {

  internal data class Result(
    val rows: List<SnapshotDiffItem>,
    val pending: List<SnapshotDiffStoringItem>
  )

  internal suspend operator fun invoke(
    previous: List<SnapshotItem>,
    tracked: List<TrackItem>,
    stored: List<SnapshotDiffStoringItem>,
    onProgress: (Int) -> Unit
  ): Result {
    val previousMap = previous.associateBy { it.packageName }
    val trackPackageNames = tracked.mapTo(HashSet()) { it.packageName }
    val storedDiffMap = stored.associateBy { it.packageName }
    val currentMap = installedAppRepository.getApplicationMap(true)
    val progressTotal = currentMap.size.coerceAtLeast(1)
    val diffList = mutableListOf<SnapshotDiffItem>()
    var progressCount = 0

    fun updateProgress() {
      onProgress(progressCount * 100 / progressTotal)
    }

    for ((packageName, snapshotItem) in previousMap) {
      currentCoroutineContext().ensureActive()
      if (packageName !in currentMap) {
        diffList.add(compareSnapshotItems(snapshotItem, null, trackPackageNames)!!)
      }
    }

    for ((packageName, packageInfo) in currentMap) {
      currentCoroutineContext().ensureActive()
      if (packageName in previousMap) {
        continue
      }

      try {
        runCatching {
          val newInfo = snapshotItemFactory.create(packageManager, packageInfo)
          diffList.add(compareSnapshotItems(null, newInfo, trackPackageNames)!!)
        }.getOrElseRecoverable { Timber.e(it) }
      } finally {
        progressCount++
        updateProgress()
      }
    }

    val pendingDiffStoreItems = mutableListOf<SnapshotDiffStoringItem>()

    for ((_, snapshotItem) in previousMap) {
      currentCoroutineContext().ensureActive()
      val presentItem = currentMap[snapshotItem.packageName] ?: continue
      try {
        runCatching {
          addChangedSnapshotDiff(
            packageManager = packageManager,
            snapshotItem = snapshotItem,
            presentItem = presentItem,
            trackPackageNames = trackPackageNames,
            storedDiffItem = storedDiffMap[snapshotItem.packageName],
            diffList = diffList,
            pendingDiffStoreItems = pendingDiffStoreItems
          )
        }.getOrElseRecoverable { Timber.e(it) }
      } finally {
        progressCount++
        updateProgress()
      }
    }

    return Result(diffList, pendingDiffStoreItems)
  }

  private fun addChangedSnapshotDiff(
    packageManager: PackageManager,
    snapshotItem: SnapshotItem,
    presentItem: PackageInfo,
    trackPackageNames: Set<String>,
    storedDiffItem: SnapshotDiffStoringItem?,
    diffList: MutableList<SnapshotDiffItem>,
    pendingDiffStoreItems: MutableList<SnapshotDiffStoringItem>
  ) {
    val presentIsArchived = presentItem.isArchivedPackage()

    if (storedDiffItem?.lastUpdatedTime != presentItem.lastUpdateTime ||
      storedDiffItem.isArchived != presentIsArchived ||
      snapshotItem.isArchived != presentIsArchived
    ) {
      createDiffItem(packageManager, snapshotItem, presentItem, trackPackageNames)?.let { item ->
        diffList.add(item)
        pendingDiffStoreItems.add(
          SnapshotDiffStoringItem(
            packageName = presentItem.packageName,
            lastUpdatedTime = presentItem.lastUpdateTime,
            isArchived = presentIsArchived,
            diffContent = item.toJson().orEmpty()
          )
        )
      }
      return
    }

    runCatching {
      storedDiffItem.diffContent.fromJson<SnapshotDiffItem>()?.let { item ->
        diffList.add(item)
      }
    }.onFailure { e ->
      if (e !is IOException) throw e
      Timber.e(e, "diffContent parsing failed")

      createDiffItem(packageManager, snapshotItem, presentItem, trackPackageNames)?.let { item ->
        diffList.add(item)
        pendingDiffStoreItems.add(
          SnapshotDiffStoringItem(
            packageName = presentItem.packageName,
            lastUpdatedTime = presentItem.lastUpdateTime,
            isArchived = presentIsArchived,
            diffContent = item.toJson().orEmpty()
          )
        )
      }
    }
  }

  private fun createDiffItem(
    packageManager: PackageManager,
    snapshotItem: SnapshotItem,
    packageInfo: PackageInfo,
    trackPackageNames: Set<String>
  ): SnapshotDiffItem? {
    if (packageInfo.getVersionCode() == snapshotItem.versionCode &&
      packageInfo.isArchivedPackage() == snapshotItem.isArchived &&
      packageInfo.lastUpdateTime == snapshotItem.lastUpdatedTime &&
      packageInfo.getPackageSize(true) == snapshotItem.packageSize &&
      snapshotItem.packageName !in trackPackageNames
    ) {
      return null
    }
    return compareSnapshotItems(
      snapshotItem,
      snapshotItemFactory.create(packageManager, packageInfo),
      trackPackageNames
    )
  }
}
