package com.absinthe.libchecker.domain.app.list.model

import com.absinthe.libchecker.domain.app.list.export.AppListExportItem

/** Read-only projection. Existing rows can be sorted and shared across generations without copying. */
interface AppListEntry : AppListExportItem {
  val installedTime: Long
  val lastUpdatedTime: Long
  val features: Int
  val variant: Short
  val isArchived: Boolean
}
