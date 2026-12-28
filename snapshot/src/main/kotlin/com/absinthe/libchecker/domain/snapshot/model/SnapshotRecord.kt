package com.absinthe.libchecker.domain.snapshot.model

/** Read-only view of one package. A database row can participate without copying its payload. */
interface SnapshotRecord {
  val packageName: String
  val timeStamp: Long
  val label: String
  val versionName: String
  val versionCode: Long
  val isArchived: Boolean
  val installedTime: Long
  val lastUpdatedTime: Long
  val isSystem: Boolean
  val abi: Short
  val targetApi: Short
  val nativeLibs: String
  val services: String
  val activities: String
  val receivers: String
  val providers: String
  val permissions: String
  val metadata: String
  val packageSize: Long
  val compileSdk: Short
  val minSdk: Short
  val dexInfo: String
  val resourceInfo: String
  val resourcesSize: Long
  val statsVersion: Int
  val dexStatsAvailable: Boolean
  val resourceStatsAvailable: Boolean

  fun hasDexStats(): Boolean = statsVersion == CURRENT_STATS_VERSION && dexStatsAvailable

  fun hasResourceStats(): Boolean = statsVersion == CURRENT_STATS_VERSION && resourceStatsAvailable

  companion object {
    const val CURRENT_STATS_VERSION = 2
  }
}
