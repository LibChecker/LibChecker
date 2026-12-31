package com.absinthe.libchecker.domain.snapshot.selection

import com.absinthe.libchecker.database.entity.SnapshotPublication
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.model.SnapshotTimestampCount
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotTimeNode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transform

class SnapshotSelection(
  private val repository: SnapshotSelectionRepository
) {
  private val selected = MutableStateFlow(repository.currentTimestamp)
  val timestamp = selected.asStateFlow()

  fun getCurrentTimestamp(): Long = timestamp.value

  @Synchronized
  fun setCurrentTimestamp(timestamp: Long) {
    if (selected.value == timestamp) return
    repository.currentTimestamp = timestamp
    selected.value = timestamp
  }

  @Synchronized
  fun replaceIfSelected(expected: Long, replacement: Long): Boolean {
    if (selected.value != expected) return false
    setCurrentTimestamp(replacement)
    return true
  }

  @Synchronized
  fun reconcile(nodes: List<SnapshotTimeNode>) {
    if (nodes.any { it.timestamp > 0 && it.timestamp == selected.value }) return
    setCurrentTimestamp(nodes.maxOfOrNull { it.timestamp }?.coerceAtLeast(0L) ?: 0L)
  }

  @Synchronized
  fun acknowledge(publication: SnapshotPublication): Boolean {
    val persisted = repository.acknowledge(publication)
    selected.value = repository.currentTimestamp
    return persisted
  }

  suspend fun restoreFrom(snapshots: SnapshotRepository) {
    snapshots.recoverSelection(this)
    reconcile(snapshots.getTimeStamps())
  }

  fun observeTarget(snapshots: SnapshotRepository): Flow<SnapshotTimestampCount> = flow {
    snapshots.recoverSelection(this@SnapshotSelection)
    emitAll(observePublishedTarget(snapshots))
  }

  // Room invalidations carry content changes even when an import keeps the same row count.
  @OptIn(ExperimentalCoroutinesApi::class)
  private fun observePublishedTarget(snapshots: SnapshotRepository): Flow<SnapshotTimestampCount> = timestamp.flatMapLatest { requested ->
    snapshots.observeTarget(requested).transform { node ->
      val target = node ?: SnapshotTimestampCount(0L, 0)
      if (target.timestamp != requested) {
        replaceIfSelected(requested, target.timestamp)
      } else if (selected.value == requested) {
        emit(target)
      }
    }
  }
}
