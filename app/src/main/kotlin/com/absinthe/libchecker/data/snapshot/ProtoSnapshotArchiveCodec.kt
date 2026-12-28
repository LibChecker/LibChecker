package com.absinthe.libchecker.data.snapshot

import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.snapshot.backup.archive.SnapshotArchiveCodec
import com.absinthe.libchecker.protocol.Snapshot
import com.absinthe.libchecker.snapshot.SnapshotArchive
import com.absinthe.libchecker.utils.dex.DexEntryInfo
import com.absinthe.libchecker.utils.dex.DexStatsCollector
import com.absinthe.libchecker.utils.dex.ResourceEntryInfo
import com.absinthe.libchecker.utils.fromJson
import com.absinthe.libchecker.utils.toJson
import java.io.InputStream
import java.io.OutputStream
import okio.buffer
import okio.sink
import okio.source

class ProtoSnapshotArchiveCodec : SnapshotArchiveCodec {

  override fun read(inputStream: InputStream): SnapshotItem? {
    return SnapshotArchive.read(inputStream.source())?.toSnapshotItem()?.let(::validateStats)
  }

  override fun write(item: SnapshotItem, outputStream: OutputStream) {
    val sink = outputStream.sink().buffer()
    SnapshotArchive.write(item.toSnapshotMessage(), sink)
    sink.emit()
  }

  private fun SnapshotItem.toSnapshotMessage() = Snapshot(
    packageName = packageName,
    timeStamp = timeStamp,
    label = label,
    versionName = versionName,
    versionCode = versionCode,
    isArchived = isArchived,
    installedTime = installedTime,
    lastUpdatedTime = lastUpdatedTime,
    isSystem = isSystem,
    abi = abi.toInt(),
    targetApi = targetApi.toInt(),
    nativeLibs = nativeLibs,
    services = services,
    activities = activities,
    receivers = receivers,
    providers = providers,
    permissions = permissions,
    metadata = metadata,
    packageSize = packageSize,
    compileSdk = compileSdk.toInt(),
    minSdk = minSdk.toInt(),
    dexInfo = dexInfo,
    resourceInfo = resourceInfo,
    resourcesSize = resourcesSize,
    statsVersion = statsVersion,
    dexStatsAvailable = dexStatsAvailable,
    resourceStatsAvailable = resourceStatsAvailable
  )

  internal fun readStaged(input: InputStream): SnapshotItem? = SnapshotArchive.read(input.source(), Int.MAX_VALUE)?.toSnapshotItem()

  private fun Snapshot.toSnapshotItem(): SnapshotItem {
    return SnapshotItem(
      id = null,
      packageName = packageName,
      timeStamp = timeStamp,
      label = label,
      versionName = versionName,
      versionCode = versionCode,
      isArchived = isArchived,
      installedTime = installedTime,
      lastUpdatedTime = lastUpdatedTime,
      isSystem = isSystem,
      abi = abi.toShort(),
      targetApi = targetApi.toShort(),
      nativeLibs = nativeLibs,
      services = services,
      activities = activities,
      receivers = receivers,
      providers = providers,
      permissions = permissions,
      metadata = metadata,
      packageSize = packageSize,
      compileSdk = compileSdk.toShort(),
      minSdk = minSdk.toShort(),
      dexInfo = dexInfo,
      resourceInfo = resourceInfo,
      resourcesSize = resourcesSize,
      statsVersion = statsVersion,
      dexStatsAvailable = dexStatsAvailable,
      resourceStatsAvailable = resourceStatsAvailable
    )
  }

  private fun validateStats(restored: SnapshotItem): SnapshotItem {
    if (restored.statsVersion != SnapshotItem.CURRENT_STATS_VERSION) {
      return restored.copy(
        dexInfo = "[]",
        resourceInfo = "[]",
        resourcesSize = 0,
        statsVersion = 0,
        dexStatsAvailable = false,
        resourceStatsAvailable = false
      )
    }

    val dexEntries = if (
      restored.dexStatsAvailable &&
      restored.dexInfo.length <= DexStatsCollector.MAX_STORED_STATS_JSON_LENGTH
    ) {
      restored.dexInfo.fromJson<List<DexEntryInfo>>()?.takeIf(DexStatsCollector::isValidStoredDexStats)
    } else {
      null
    }
    val resourceEntries = if (
      restored.resourceStatsAvailable &&
      restored.resourceInfo.length <= DexStatsCollector.MAX_STORED_STATS_JSON_LENGTH
    ) {
      restored.resourceInfo.fromJson<List<ResourceEntryInfo>>()?.takeIf { entries ->
        DexStatsCollector.isValidStoredResourceStats(entries, restored.resourcesSize)
      }
    } else {
      null
    }
    return restored.copy(
      dexInfo = dexEntries?.toJson().orEmpty().ifEmpty { "[]" },
      resourceInfo = resourceEntries?.toJson().orEmpty().ifEmpty { "[]" },
      resourcesSize = resourceEntries?.sumOf(ResourceEntryInfo::size) ?: 0,
      dexStatsAvailable = dexEntries != null,
      resourceStatsAvailable = resourceEntries != null
    )
  }
}
