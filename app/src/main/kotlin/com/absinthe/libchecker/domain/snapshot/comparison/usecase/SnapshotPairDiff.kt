package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem

internal fun snapshotPairDiff(
  oldInfo: SnapshotItem,
  newInfo: SnapshotItem,
  packageName: String,
  updateTime: Long,
  tracked: Boolean = false
): SnapshotDiffItem {
  val hasComparableDexStats = oldInfo.hasDexStats() && newInfo.hasDexStats()
  val hasComparableResourceStats =
    oldInfo.hasResourceStats() && newInfo.hasResourceStats()
  return SnapshotDiffItem(
    packageName = packageName,
    updateTime = updateTime,
    labelDiff = SnapshotDiffItem.DiffNode(oldInfo.label, newInfo.label),
    versionNameDiff = SnapshotDiffItem.DiffNode(oldInfo.versionName, newInfo.versionName),
    versionCodeDiff = SnapshotDiffItem.DiffNode(oldInfo.versionCode, newInfo.versionCode),
    abiDiff = SnapshotDiffItem.DiffNode(oldInfo.abi, newInfo.abi),
    targetApiDiff = SnapshotDiffItem.DiffNode(oldInfo.targetApi, newInfo.targetApi),
    compileSdkDiff = SnapshotDiffItem.DiffNode(oldInfo.compileSdk, newInfo.compileSdk),
    minSdkDiff = SnapshotDiffItem.DiffNode(oldInfo.minSdk, newInfo.minSdk),
    nativeLibsDiff = SnapshotDiffItem.DiffNode(oldInfo.nativeLibs, newInfo.nativeLibs),
    servicesDiff = SnapshotDiffItem.DiffNode(oldInfo.services, newInfo.services),
    activitiesDiff = SnapshotDiffItem.DiffNode(oldInfo.activities, newInfo.activities),
    receiversDiff = SnapshotDiffItem.DiffNode(oldInfo.receivers, newInfo.receivers),
    providersDiff = SnapshotDiffItem.DiffNode(oldInfo.providers, newInfo.providers),
    permissionsDiff = SnapshotDiffItem.DiffNode(oldInfo.permissions, newInfo.permissions),
    metadataDiff = SnapshotDiffItem.DiffNode(oldInfo.metadata, newInfo.metadata),
    packageSizeDiff = SnapshotDiffItem.DiffNode(oldInfo.packageSize, newInfo.packageSize),
    dexInfoDiff = if (hasComparableDexStats) {
      SnapshotDiffItem.DiffNode(oldInfo.dexInfo, newInfo.dexInfo)
    } else {
      SnapshotDiffItem.DiffNode("")
    },
    resourcesSizeDiff = if (hasComparableResourceStats) {
      SnapshotDiffItem.DiffNode(oldInfo.resourcesSize, newInfo.resourcesSize)
    } else {
      SnapshotDiffItem.DiffNode(0L)
    },
    resourceInfoDiff = if (hasComparableResourceStats) {
      SnapshotDiffItem.DiffNode(oldInfo.resourceInfo, newInfo.resourceInfo)
    } else {
      SnapshotDiffItem.DiffNode("")
    },
    isTrackItem = tracked,
    archivedDiff = SnapshotDiffItem.DiffNode(oldInfo.isArchived, newInfo.isArchived)
  )
}
