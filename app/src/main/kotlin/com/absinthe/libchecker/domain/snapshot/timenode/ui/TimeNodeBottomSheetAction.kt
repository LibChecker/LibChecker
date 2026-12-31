package com.absinthe.libchecker.domain.snapshot.timenode.ui

import android.graphics.Rect
import com.absinthe.libchecker.domain.snapshot.timenode.model.DayContribution
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotTimeNodeItem
sealed interface TimeNodeBottomSheetAction {
  data class SelectItem(
    val item: SnapshotTimeNodeItem
  ) : TimeNodeBottomSheetAction

  data class SelectTile(
    val dayContribution: DayContribution,
    val anchorRect: Rect
  ) : TimeNodeBottomSheetAction

  data class AddApk(
    val isLeft: Boolean
  ) : TimeNodeBottomSheetAction

  data class SetAutoRemoveEnabled(
    val enabled: Boolean
  ) : TimeNodeBottomSheetAction
}
