package com.absinthe.libchecker.ui.home

import android.graphics.drawable.Drawable
import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.home.recent.RecentVisit

data class RecentVisitItem(
  val visit: RecentVisit,
  val label: String,
  val icon: Drawable,
  val app: AppListEntry? = null,
  val tintIcon: Boolean = false
)
