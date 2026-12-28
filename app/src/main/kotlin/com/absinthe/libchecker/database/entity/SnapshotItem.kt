package com.absinthe.libchecker.database.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.absinthe.libchecker.domain.snapshot.model.SnapshotRecord

@Entity(
  tableName = "snapshot_table",
  indices = [Index(value = ["timeStamp", "packageName"])]
)
data class SnapshotItem(
  @PrimaryKey(autoGenerate = true)
  var id: Int?,
  override val packageName: String,
  override var timeStamp: Long,
  override val label: String,
  override val versionName: String,
  override val versionCode: Long,
  @ColumnInfo(defaultValue = "0")
  override val isArchived: Boolean,
  override val installedTime: Long,
  override val lastUpdatedTime: Long,
  override val isSystem: Boolean,
  override val abi: Short,
  override val targetApi: Short,
  override val nativeLibs: String,
  override val services: String,
  override val activities: String,
  override val receivers: String,
  override val providers: String,
  override val permissions: String,
  override val metadata: String,
  override val packageSize: Long,
  override val compileSdk: Short,
  override val minSdk: Short,
  @ColumnInfo(defaultValue = "'[]'")
  override val dexInfo: String = "[]",
  @ColumnInfo(defaultValue = "'[]'")
  override val resourceInfo: String = "[]",
  @ColumnInfo(defaultValue = "0")
  override val resourcesSize: Long = 0,
  @ColumnInfo(defaultValue = "0")
  override val statsVersion: Int = 0,
  @ColumnInfo(defaultValue = "0")
  override val dexStatsAvailable: Boolean = false,
  @ColumnInfo(defaultValue = "0")
  override val resourceStatsAvailable: Boolean = false
) : SnapshotRecord {
  companion object {
    const val CURRENT_STATS_VERSION = SnapshotRecord.CURRENT_STATS_VERSION
  }
}
