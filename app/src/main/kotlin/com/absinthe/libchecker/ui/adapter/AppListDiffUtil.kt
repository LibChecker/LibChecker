package com.absinthe.libchecker.ui.adapter

import androidx.recyclerview.widget.DiffUtil
import com.absinthe.libchecker.domain.app.list.model.AppListEntry

class AppListDiffUtil : DiffUtil.ItemCallback<AppListEntry>() {

  override fun areItemsTheSame(oldItem: AppListEntry, newItem: AppListEntry): Boolean {
    return oldItem.packageName == newItem.packageName
  }

  override fun areContentsTheSame(oldItem: AppListEntry, newItem: AppListEntry): Boolean {
    return oldItem.label == newItem.label &&
      oldItem.abi == newItem.abi &&
      oldItem.versionName == newItem.versionName &&
      oldItem.lastUpdatedTime == newItem.lastUpdatedTime
  }
}
