package com.absinthe.libchecker.snapshot

import com.absinthe.libchecker.domain.snapshot.model.SnapshotRecord
import com.absinthe.libchecker.protocol.Snapshot

/** Match the app's historical narrowing of unsigned ABI and SDK fields. */
class ArchiveRecord internal constructor(val message: Snapshot) : SnapshotRecord {
  override val packageName get() = message.packageName
  override val timeStamp get() = message.timeStamp
  override val label get() = message.label
  override val versionName get() = message.versionName
  override val versionCode get() = message.versionCode
  override val isArchived get() = message.isArchived
  override val installedTime get() = message.installedTime
  override val lastUpdatedTime get() = message.lastUpdatedTime
  override val isSystem get() = message.isSystem
  override val abi get() = message.abi.toShort()
  override val targetApi get() = message.targetApi.toShort()
  override val nativeLibs get() = message.nativeLibs
  override val services get() = message.services
  override val activities get() = message.activities
  override val receivers get() = message.receivers
  override val providers get() = message.providers
  override val permissions get() = message.permissions
  override val metadata get() = message.metadata
  override val packageSize get() = message.packageSize
  override val compileSdk get() = message.compileSdk.toShort()
  override val minSdk get() = message.minSdk.toShort()
  override val dexInfo get() = message.dexInfo
  override val resourceInfo get() = message.resourceInfo
  override val resourcesSize get() = message.resourcesSize
  override val statsVersion get() = message.statsVersion
  override val dexStatsAvailable get() = message.dexStatsAvailable
  override val resourceStatsAvailable get() = message.resourceStatsAvailable
}
