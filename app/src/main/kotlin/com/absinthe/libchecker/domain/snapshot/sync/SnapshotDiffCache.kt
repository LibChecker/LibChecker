package com.absinthe.libchecker.domain.snapshot.sync

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// The persisted diff table is shared by every screen and has no baseline column.
// Serialize its readers with invalidations, including transactions replacing snapshot rows.
internal object SnapshotDiffCache {
  private val mutex = Mutex()

  suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { block() }
}
