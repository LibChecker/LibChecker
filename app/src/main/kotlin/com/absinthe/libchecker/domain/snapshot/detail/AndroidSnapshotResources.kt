package com.absinthe.libchecker.domain.snapshot.detail

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailItemDisplayData
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailRuleChipDisplayData
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailStatusCount
import com.absinthe.libchecker.domain.snapshot.model.ADDED
import com.absinthe.libchecker.domain.snapshot.model.CHANGED
import com.absinthe.libchecker.domain.snapshot.model.MOVED
import com.absinthe.libchecker.domain.snapshot.model.REMOVED

internal enum class SnapshotStatusResources(
  @DrawableRes val iconRes: Int,
  @ColorRes val colorRes: Int,
  @StringRes val labelRes: Int
) {
  Added(R.drawable.ic_add, R.color.snapshot_status_added, R.string.snapshot_indicator_added),
  Removed(R.drawable.ic_remove, R.color.snapshot_status_removed, R.string.snapshot_indicator_removed),
  Changed(R.drawable.ic_changed, R.color.snapshot_status_changed, R.string.snapshot_indicator_changed),
  Moved(R.drawable.ic_move, R.color.snapshot_status_moved, R.string.snapshot_indicator_moved)
}

internal fun snapshotStatusResources(type: Int) = when (type) {
  ADDED -> SnapshotStatusResources.Added
  REMOVED -> SnapshotStatusResources.Removed
  CHANGED -> SnapshotStatusResources.Changed
  MOVED -> SnapshotStatusResources.Moved
  else -> throw IllegalArgumentException("wrong diff type")
}

internal val SnapshotDetailItemDisplayData.status get() = snapshotStatusResources(item.diffType)
internal val SnapshotDetailStatusCount.status get() = snapshotStatusResources(diffType)

@get:DrawableRes
internal val SnapshotDetailRuleChipDisplayData.iconRes get() = (icon as? AndroidRuleIcon)?.resource ?: 0
