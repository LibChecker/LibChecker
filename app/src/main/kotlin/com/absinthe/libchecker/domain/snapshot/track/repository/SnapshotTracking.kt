package com.absinthe.libchecker.domain.snapshot.track.repository

import com.absinthe.libchecker.domain.snapshot.track.model.TrackedAppListItem
import kotlinx.coroutines.flow.StateFlow

interface SnapshotTracking {
  val revisions: StateFlow<Long>
  suspend fun trackedPackages(): Set<String>
  fun getItems(): List<TrackedAppListItem>
  suspend fun setPackageTracked(packageName: String, tracked: Boolean)
}
