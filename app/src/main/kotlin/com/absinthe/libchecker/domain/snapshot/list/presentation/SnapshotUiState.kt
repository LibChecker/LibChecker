package com.absinthe.libchecker.domain.snapshot.list.presentation

import com.absinthe.libchecker.domain.snapshot.display.SnapshotDashboardCount
import com.absinthe.libchecker.domain.snapshot.list.model.CaptureState
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotListContent
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotSystemPropChange
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDropTarget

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

  fun begin(nextCapture: CaptureState) = copy(
    capture = nextCapture,
    comparing = true,
    comparisonFailed = false,
    comparisonProgress = 0,
    comparisonId = comparisonId + 1
  )

  // A restore can replace history without changing the timestamp.
  fun matches(time: Long, target: SnapshotDropTarget?) = timestamp == time && dropTarget == target

  fun publish(time: Long, target: SnapshotDropTarget?, content: SnapshotListContent): SnapshotUiState {
    val retainDashboard = matches(time, target)
    return copy(
      timestamp = time,
      rows = content,
      comparing = false,
      dropTarget = target,
      count = count.takeIf { retainDashboard },
      systemProps = if (retainDashboard) systemProps else emptyList()
    )
  }
}
