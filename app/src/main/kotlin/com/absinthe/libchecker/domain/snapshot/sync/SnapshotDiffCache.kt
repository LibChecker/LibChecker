package com.absinthe.libchecker.domain.snapshot.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// The persisted diff table is shared by every screen and has no baseline column.
// Serialize its readers with invalidations, including transactions replacing snapshot rows.
internal object SnapshotDiffCache {
  private val mutex = Mutex()

  private val revision = MutableStateFlow(0L)
  val inputRevisions = revision.asStateFlow()

  // History and tracking both affect comparisons. Advance before unlocking, even if
  // cancellation obscured a committed write. Cache maintenance alone changes neither.
  suspend fun <T> mutateInputs(block: suspend () -> T): T = mutex.withLock {
    try {
      block()
    } finally {
      revision.value++
    }
  }

  suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { block() }
}
