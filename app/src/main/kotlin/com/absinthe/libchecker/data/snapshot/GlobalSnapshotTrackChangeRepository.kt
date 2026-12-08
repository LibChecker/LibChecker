package com.absinthe.libchecker.data.snapshot

import com.absinthe.libchecker.domain.snapshot.track.repository.SnapshotTrackChangeRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class GlobalSnapshotTrackChangeRepository : SnapshotTrackChangeRepository {
  private val revision = MutableStateFlow(0L)
  override val revisions = revision.asStateFlow()

  override fun markChanged() {
    revision.update { it + 1 }
  }
}
