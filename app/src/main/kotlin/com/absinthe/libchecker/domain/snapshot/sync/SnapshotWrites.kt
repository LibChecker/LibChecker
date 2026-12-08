package com.absinthe.libchecker.domain.snapshot.sync

import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class SnapshotDropTarget(val timestamp: Long, val revision: String)

/** Serialize history mutations and file replacement. Always acquire this before the diff cache lock. */
internal object SnapshotWrites {
  private val mutex = Mutex()

  private val revision = MutableStateFlow(UUID.randomUUID().toString())
  val revisions = revision.asStateFlow()

  fun target(timestamp: Long): SnapshotDropTarget = SnapshotDropTarget(timestamp, revision.value)

  suspend fun <T> mutate(block: suspend () -> T): T = mutex.withLock {
    try {
      block()
    } finally {
      // A dialog opened before an import must not delete replacement rows at the same timestamp.
      revision.value = UUID.randomUUID().toString()
    }
  }

  suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { block() }
}
