package com.absinthe.libchecker.database.entity

import android.os.Parcelable
import androidx.room3.Entity
import androidx.room3.PrimaryKey
import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import kotlinx.parcelize.Parcelize

@Parcelize
@Entity(tableName = "item_table")
data class LCItem(
  @PrimaryKey override val packageName: String,
  override val label: String,
  override val versionName: String,
  override val versionCode: Long,
  override val installedTime: Long,
  override val lastUpdatedTime: Long,
  override val isSystem: Boolean,
  override val abi: Short,
  override val features: Int,
  override val targetApi: Short,
  override val variant: Short
) : Parcelable,
  AppListEntry {
  override val isArchived: Boolean
    get() = versionName == ARCHIVED_VERSION_NAME

  companion object {
    const val ARCHIVED_VERSION_NAME = "Archived"
  }
}
