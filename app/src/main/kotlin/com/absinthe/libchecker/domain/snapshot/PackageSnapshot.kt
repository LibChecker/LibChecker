package com.absinthe.libchecker.domain.snapshot

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.dex.DexStatsCollector
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.getCompileSdkVersion
import com.absinthe.libchecker.utils.extensions.getPackageSize
import com.absinthe.libchecker.utils.extensions.getPermissionsList
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import java.util.zip.ZipEntry

// Installed packages load activities separately to limit Binder payloads.
internal const val SNAPSHOT_COMPONENT_FLAGS = PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or
  PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS or PackageManager.GET_META_DATA

/** Decoded values from the same package read that produced the serialized snapshot row. */
class SnapshotFields internal constructor(
  internal val abi: Int,
  internal val libraries: List<LibStringItem>,
  internal val activities: List<String>,
  internal val services: List<String>,
  internal val receivers: List<String>,
  internal val providers: List<String>,
  internal val permissions: List<String>,
  internal val metadata: List<LibStringItem>,
  internal val stats: DexStatsCollector.DexStats
)

// Only the caller resolves missing package fields. An archive must never borrow installed components.
internal fun PackageInfo.readSnapshotFields(
  components: PackageInfo = this,
  activityNames: List<String> = PackageUtils.getComponentStringList(this, ACTIVITY, false),
  abi: Int? = null,
  archiveSplits: List<String>? = null,
  collectStats: (PackageInfo, MutableMap<String, List<ZipEntry>>) -> DexStatsCollector.DexStats = DexStatsCollector::collect
): SnapshotFields {
  val entries = mutableMapOf<String, List<ZipEntry>>()
  val stats = collectStats(this, entries)
  val (resolvedAbi, libraries) = NativeLibraryAnalyzer.snapshotNativeInfo(this, abi, entries, archiveSplits)
  return SnapshotFields(
    abi = resolvedAbi,
    libraries = libraries,
    activities = activityNames,
    services = PackageUtils.getComponentStringList(components, SERVICE, false),
    receivers = PackageUtils.getComponentStringList(components, RECEIVER, false),
    providers = PackageUtils.getComponentStringList(components, PROVIDER, false),
    permissions = components.getPermissionsList(),
    metadata = PackageUtils.getMetaDataItems(components),
    stats = stats
  )
}

internal fun PackageInfo.toPackageSnapshot(
  timestamp: Long,
  label: String,
  fields: SnapshotFields = readSnapshotFields(),
  packageSize: Long = getPackageSize(true)
): SnapshotItem {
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
    abi = fields.abi.toShort(),
    targetApi = app?.targetSdkVersion?.toShort() ?: 0,
    compileSdk = getCompileSdkVersion().toShort(),
    minSdk = app?.minSdkVersion?.toShort() ?: 0,
    nativeLibs = SnapshotJsonLists.items.write(fields.libraries),
    activities = SnapshotJsonLists.writeNames(fields.activities),
    services = SnapshotJsonLists.writeNames(fields.services),
    receivers = SnapshotJsonLists.writeNames(fields.receivers),
    providers = SnapshotJsonLists.writeNames(fields.providers),
    permissions = SnapshotJsonLists.writeNames(fields.permissions),
    metadata = SnapshotJsonLists.items.write(fields.metadata),
    packageSize = packageSize,
    dexInfo = SnapshotJsonLists.dex.write(fields.stats.entries),
    resourceInfo = SnapshotJsonLists.resources.write(fields.stats.resourceEntries),
    resourcesSize = fields.stats.resourcesSize,
    statsVersion = SnapshotItem.CURRENT_STATS_VERSION,
    dexStatsAvailable = fields.stats.isDexComplete,
    resourceStatsAvailable = fields.stats.isResourceComplete
  )
}
