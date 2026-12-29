package com.absinthe.libchecker.database.entity

import android.os.Parcelable
import androidx.room3.Entity
import androidx.room3.PrimaryKey
import com.absinthe.libchecker.domain.app.list.export.AppListExportItem
import kotlinx.parcelize.Parcelize

@Parcelize
@Entity(tableName = "item_table")
data class LCItem(
  @PrimaryKey override val packageName: String,
  override val label: String,
  override val versionName: String,
  override val versionCode: Long,
  val installedTime: Long,
  val lastUpdatedTime: Long,
  override val isSystem: Boolean,
  override val abi: Short,
  val features: Int,
  override val targetApi: Short,
  val variant: Short
) : Parcelable,
  AppListExportItem {
  val isArchived: Boolean
    get() = versionName == ARCHIVED_VERSION_NAME

  companion object {
    const val ARCHIVED_VERSION_NAME = "Archived"
  }
}
