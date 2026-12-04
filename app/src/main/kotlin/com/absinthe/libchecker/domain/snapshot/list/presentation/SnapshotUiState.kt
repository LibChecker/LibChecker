package com.absinthe.libchecker.domain.snapshot.list.presentation

import android.content.res.Resources
import com.absinthe.libchecker.domain.snapshot.display.SnapshotDashboardCount
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotListContent
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotSystemPropChange
import com.absinthe.libchecker.domain.snapshot.list.model.buildSnapshotSystemPropDisplayData

internal data class SnapshotUiState(
  val timestamp: Long = 0L,
  val rows: SnapshotListContent? = null,
  val count: SnapshotDashboardCount? = null,
  val systemProps: List<SnapshotSystemPropChange> = emptyList(),
  val comparing: Boolean = false
) {
  fun displaySystemProps(resources: Resources) = systemProps.map { change ->
    buildSnapshotSystemPropDisplayData(resources.getString(change.labelRes), change.displayValue)
  }
}
