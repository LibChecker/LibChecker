package com.absinthe.libchecker.domain.snapshot.list.ui

import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotListContent
import com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotUiState
import com.absinthe.libchecker.domain.snapshot.list.ui.adapter.SnapshotAdapter
import com.absinthe.libchecker.domain.snapshot.list.usecase.stableSnapshotDiffItemIdFor
import com.absinthe.libchecker.ui.animator.ParticleRemoveItemAnimator
import com.absinthe.libchecker.utils.extensions.setSpaceFooterView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class SnapshotListRenderer(
  val adapter: SnapshotAdapter,
  private val scope: CoroutineScope,
  private val dashboard: (SnapshotUiState) -> Unit,
  private val onCommitted: (SnapshotListContent) -> Unit
) {
  val animator = ParticleRemoveItemAnimator()
  private var latest = SnapshotUiState()
  private var displayed: SnapshotUiState? = null
  private var job: Job? = null
  private var committing = false

  fun hasCommitted(state: SnapshotUiState) = !state.busy && displayed?.comparisonId == state.comparisonId

  fun render(state: SnapshotUiState) {
    val previous = latest
    latest = state
    if (committing) return
    if (state.comparing) {
      job?.cancel()
    } else if (state.rows != null && displayed?.rows === state.rows) {
      displayed = state
      if (previous.timestamp != state.timestamp || previous.count != state.count || previous.systemProps != state.systemProps) {
        dashboard(state)
      }
    } else if (previous.comparing || previous.rows !== state.rows) {
      submitLatest()
    }
  }

  private fun submitLatest() {
    val state = latest
    val rows = state.rows ?: return
    job?.cancel()
    job = scope.launch {
      val before = displayed
      val changes = withContext(Dispatchers.Default) { snapshotRowChanges(before, state) }
      animator.prepareParticleRemovals(changes.removals)
      // A submitted diff cannot be cancelled. Plan the next update against what actually committed.
      committing = true
      adapter.submitList(rows.items) {
        committing = false
        if (!scope.isActive) return@submitList
        adapter.bind(rows.renderState)
        changes.rebind.forEach { adapter.notifyItemChanged(it) }
        displayed = state
        if (latest.comparing) return@submitList
        if (latest.rows !== rows) {
          submitLatest()
          return@submitList
        }
        dashboard(latest)
        onCommitted(rows)
        adapter.setSpaceFooterView()
      }
    }
  }
}

internal data class SnapshotRowChanges(val removals: List<Long>, val rebind: List<Int>)

internal fun snapshotRowChanges(previous: SnapshotUiState?, next: SnapshotUiState): SnapshotRowChanges {
  val before = previous?.rows ?: return SnapshotRowChanges(emptyList(), emptyList())
  val after = checkNotNull(next.rows)
  val old = before.renderState
  val new = after.renderState
  val styleChanged = old.highlightText != new.highlightText || old.displayOptions != new.displayOptions
  val animate = !styleChanged && before.hideUnchanged == after.hideUnchanged && previous.timestamp == next.timestamp
  // Only identities that actually left the displayed list can animate. Replaying state has no removals.
  val remaining = before.items.mapTo(mutableSetOf(), ::stableSnapshotDiffItemIdFor)
  val rebind = after.items.indices.filter { index ->
    val item = after.items[index]
    if (!remaining.remove(stableSnapshotDiffItemIdFor(item))) return@filter false
    val name = item.packageName
    styleChanged || (name in old.apexPackageNames) != (name in new.apexPackageNames) ||
      old.packageIconSources[name] != new.packageIconSources[name]
  }
  return SnapshotRowChanges(if (animate) remaining.toList() else emptyList(), rebind)
}
