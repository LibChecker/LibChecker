package com.absinthe.libchecker.domain.snapshot.list.presentation

import android.content.res.Resources
import com.absinthe.libchecker.domain.snapshot.display.SnapshotDashboardCount
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotListContent
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotSystemPropChange
import com.absinthe.libchecker.domain.snapshot.list.model.buildSnapshotSystemPropDisplayData
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDropTarget
import com.absinthe.libchecker.services.CaptureState

internal data class SnapshotUiState(
  val timestamp: Long = 0L,
  val rows: SnapshotListContent? = null,
  val count: SnapshotDashboardCount? = null,
  val systemProps: List<SnapshotSystemPropChange> = emptyList(),
  val comparing: Boolean = false,
  val comparisonFailed: Boolean = false,
  val dropTarget: SnapshotDropTarget? = null,
  val comparisonId: Long = 0,
  val query: String = "",
  val comparisonProgress: Int = 0,
  val capture: CaptureState = CaptureState.Idle
) {
  val busy get() = capture is CaptureState.Active || comparing || rows == null
  val progress get() = when (val active = capture) {
    is CaptureState.Running -> active.percent
    is CaptureState.Starting -> 0
    else -> comparisonProgress
  }

  fun displaySystemProps(resources: Resources) = systemProps.map { change ->
    buildSnapshotSystemPropDisplayData(resources.getString(change.labelRes), change.displayValue)
  }
}
