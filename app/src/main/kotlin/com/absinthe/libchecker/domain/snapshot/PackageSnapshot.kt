package com.absinthe.libchecker.domain.snapshot

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.dex.DexStatsCollector
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.getCompileSdkVersion
import com.absinthe.libchecker.utils.extensions.getPackageSize
import com.absinthe.libchecker.utils.extensions.getPermissionsList
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import com.absinthe.libchecker.utils.toJson

// Installed packages load activities separately to limit Binder payloads.
internal const val SNAPSHOT_COMPONENT_FLAGS = PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or
  PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS or PackageManager.GET_META_DATA

// Only the caller resolves missing package fields. An archive must never borrow installed components.
internal fun PackageInfo.toPackageSnapshot(
  timestamp: Long,
  label: String,
  components: PackageInfo = this,
  activityNames: List<String> = PackageUtils.getComponentStringList(this, ACTIVITY, false),
  abi: Int = NativeLibraryAnalyzer.getAbi(this)
): SnapshotItem {
  val stats = DexStatsCollector.collect(this)
  val app = applicationInfo
  return SnapshotItem(
    id = null,
    packageName = packageName,
    timeStamp = timestamp,
    label = label,
    versionName = versionName.orEmpty(),
    versionCode = getVersionCode(),
    isArchived = isArchivedPackage(),
    installedTime = firstInstallTime,
    lastUpdatedTime = lastUpdateTime,
    isSystem = ((app?.flags ?: 0) and ApplicationInfo.FLAG_SYSTEM) != 0,
    abi = abi.toShort(),
    targetApi = app?.targetSdkVersion?.toShort() ?: 0,
    compileSdk = getCompileSdkVersion().toShort(),
    minSdk = app?.minSdkVersion?.toShort() ?: 0,
    nativeLibs = NativeLibraryAnalyzer.getNativeDirLibs(this).toJson().orEmpty(),
    activities = activityNames.toJson().orEmpty(),
    services = PackageUtils.getComponentStringList(components, SERVICE, false).toJson().orEmpty(),
    receivers = PackageUtils.getComponentStringList(components, RECEIVER, false).toJson().orEmpty(),
    providers = PackageUtils.getComponentStringList(components, PROVIDER, false).toJson().orEmpty(),
    permissions = components.getPermissionsList().toJson().orEmpty(),
    metadata = PackageUtils.getMetaDataItems(components).toJson().orEmpty(),
    packageSize = getPackageSize(true),
    dexInfo = stats.entries.toJson().orEmpty(),
    resourceInfo = stats.resourceEntries.toJson().orEmpty(),
    resourcesSize = stats.resourcesSize,
    statsVersion = SnapshotItem.CURRENT_STATS_VERSION,
    dexStatsAvailable = stats.isDexComplete,
    resourceStatsAvailable = stats.isResourceComplete
  )
}
