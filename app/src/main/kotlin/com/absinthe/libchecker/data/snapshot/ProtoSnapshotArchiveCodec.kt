package com.absinthe.libchecker.data.snapshot

import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.snapshot.backup.archive.SnapshotArchiveCodec
import com.absinthe.libchecker.protocol.Snapshot
import com.absinthe.libchecker.snapshot.SnapshotArchive
import java.io.InputStream
import java.io.OutputStream
import okio.buffer
import okio.sink
import okio.source

class ProtoSnapshotArchiveCodec : SnapshotArchiveCodec {

  override fun read(inputStream: InputStream): SnapshotItem? {
    return SnapshotArchive.readValidated(inputStream.source())?.toSnapshotItem()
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
}
