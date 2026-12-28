package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.model.SnapshotRecord

fun snapshotPairDiff(
  oldInfo: SnapshotRecord,
  newInfo: SnapshotRecord?,
  packageName: String,
  updateTime: Long,
  tracked: Boolean = false,
  activitiesComplete: Boolean = true
): SnapshotDiffItem {
  // A single-sided row retains its original payload even for historical stats.
  val hasComparableDexStats = newInfo == null || (oldInfo.hasDexStats() && newInfo.hasDexStats())
  val hasComparableResourceStats =
    newInfo == null || (oldInfo.hasResourceStats() && newInfo.hasResourceStats())
  return SnapshotDiffItem(
    packageName = packageName,
    updateTime = updateTime,
    labelDiff = SnapshotDiffItem.DiffNode(oldInfo.label, newInfo?.label),
    versionNameDiff = SnapshotDiffItem.DiffNode(oldInfo.versionName, newInfo?.versionName),
    versionCodeDiff = SnapshotDiffItem.DiffNode(oldInfo.versionCode, newInfo?.versionCode),
    abiDiff = SnapshotDiffItem.DiffNode(oldInfo.abi, newInfo?.abi),
    targetApiDiff = SnapshotDiffItem.DiffNode(oldInfo.targetApi, newInfo?.targetApi),
    compileSdkDiff = SnapshotDiffItem.DiffNode(oldInfo.compileSdk, newInfo?.compileSdk),
    minSdkDiff = SnapshotDiffItem.DiffNode(oldInfo.minSdk, newInfo?.minSdk),
    nativeLibsDiff = textDiff(oldInfo.nativeLibs, newInfo?.nativeLibs),
    servicesDiff = textDiff(oldInfo.services, newInfo?.services),
    activitiesDiff = if (activitiesComplete) textDiff(oldInfo.activities, newInfo?.activities) else SnapshotDiffItem.DiffNode(oldInfo.activities),
    receiversDiff = textDiff(oldInfo.receivers, newInfo?.receivers),
    providersDiff = textDiff(oldInfo.providers, newInfo?.providers),
    permissionsDiff = textDiff(oldInfo.permissions, newInfo?.permissions),
    metadataDiff = textDiff(oldInfo.metadata, newInfo?.metadata),
    packageSizeDiff = SnapshotDiffItem.DiffNode(oldInfo.packageSize, newInfo?.packageSize),
    dexInfoDiff = if (hasComparableDexStats) {
      textDiff(oldInfo.dexInfo, newInfo?.dexInfo)
    } else {
      SnapshotDiffItem.DiffNode("")
    },
    resourcesSizeDiff = if (hasComparableResourceStats) {
      SnapshotDiffItem.DiffNode(oldInfo.resourcesSize, newInfo?.resourcesSize)
    } else {
      SnapshotDiffItem.DiffNode(0L)
    },
    resourceInfoDiff = if (hasComparableResourceStats) {
      textDiff(oldInfo.resourceInfo, newInfo?.resourceInfo)
    } else {
      SnapshotDiffItem.DiffNode("")
    },
    isTrackItem = tracked,
    archivedDiff = SnapshotDiffItem.DiffNode(oldInfo.isArchived, newInfo?.isArchived),
    activitiesIncomplete = !activitiesComplete || oldInfo.activities.isBlank() || newInfo?.activities?.isBlank() == true,
    otherDetailsIncomplete = oldInfo.hasMissingDetails() || newInfo?.hasMissingDetails() == true
  )
}

// An unchanged payload only needs one retained String even though both sides are serialized.
private fun textDiff(old: String, new: String?) = SnapshotDiffItem.DiffNode(old, if (old == new) old else new)

private fun SnapshotRecord.hasMissingDetails() = nativeLibs.isBlank() || services.isBlank() || receivers.isBlank() ||
  providers.isBlank() || permissions.isBlank() || metadata.isBlank() ||
  (!isArchived && statsVersion == SnapshotRecord.CURRENT_STATS_VERSION && (!dexStatsAvailable || !resourceStatsAvailable)) ||
  (hasDexStats() && dexInfo.isBlank()) || (hasResourceStats() && resourceInfo.isBlank())
