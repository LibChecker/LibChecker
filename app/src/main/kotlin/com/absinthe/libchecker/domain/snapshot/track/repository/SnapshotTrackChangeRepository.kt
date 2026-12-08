package com.absinthe.libchecker.domain.snapshot.track.repository

import kotlinx.coroutines.flow.StateFlow

interface SnapshotTrackChangeRepository {
  val revisions: StateFlow<Long>
  fun markChanged()
}
