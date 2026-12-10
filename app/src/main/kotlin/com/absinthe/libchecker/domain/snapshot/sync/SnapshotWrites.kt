package com.absinthe.libchecker.domain.snapshot.sync

import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class SnapshotDropTarget(val timestamp: Long, val revision: String)

data class SnapshotPruneResult(val remainingTimeStamps: List<TimeStampItem>, val selectedTimestamp: Long)

/** Serialize history mutations and file replacement. Always acquire this before the diff cache lock. */
internal object SnapshotWrites {
  private val mutex = Mutex()

  private val revision = MutableStateFlow(UUID.randomUUID().toString())
  val revisions = revision.asStateFlow()

  fun target(timestamp: Long): SnapshotDropTarget = SnapshotDropTarget(timestamp, revision.value)

  fun isCurrent(candidate: SnapshotDropTarget?, timestamp: Long): Boolean = candidate == target(timestamp)

  suspend fun prune(
    repository: SnapshotRepository,
    selection: SnapshotSelection,
    expected: SnapshotDropTarget? = null,
    remove: suspend () -> Unit
  ): SnapshotPruneResult = mutate {
    SnapshotDiffCache.mutateInputs {
      repository.recoverSelection(selection)
      check(expected == null || expected.revision == revision.value) { "Snapshot history changed during confirmation" }
      remove()
      val remaining = repository.getTimeStamps()
      selection.reconcile(remaining)
      SnapshotPruneResult(remaining, selection.getCurrentTimestamp())
    }
  }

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
