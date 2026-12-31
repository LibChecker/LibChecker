package com.absinthe.libchecker.domain.app.sync

import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.app.model.PackageDisplayChange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update

internal class AppListSnapshots(
  roomItems: Flow<List<AppListEntry>>,
  scope: CoroutineScope,
  displayChanges: StateFlow<PackageDisplayChange> = MutableStateFlow(PackageDisplayChange())
) {
  data class Snapshot(
    val items: List<AppListEntry>,
    val revision: Long,
    val replacements: Map<String, Long> = emptyMap(),
    val display: PackageDisplayChange = PackageDisplayChange()
  ) {
    fun isDisplayDeltaAfter(previous: Snapshot): Boolean = display.revision == previous.display.revision + 1 && revision == previous.revision && areAppListItemsEquivalent(previous.items, items)
  }

  private data class Writes(val active: Int = 0, val completed: Long = 0, val revision: Long = 0, val replacements: Map<String, Long> = emptyMap())

  private val writes = MutableStateFlow(Writes())

  // Restart the cold Room query after the last writer, even if all writes finished
  // before the collector ran. Discard buffered or replayed results from older queries.
  @OptIn(ExperimentalCoroutinesApi::class)
  private val snapshots = writes.flatMapLatest { state ->
    if (state.active > 0) emptyFlow() else roomItems.map { state to it }
  }.shareIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)
    .filter { (state, _) -> state == writes.value }

  val items = snapshots.map { it.second }

  var latest: Snapshot? = null
    private set

  fun currentItem(row: AppListEntry): AppListEntry {
    // A submitted adapter diff may still show the previous version of this package.
    val current = latest?.items?.firstOrNull { it.packageName == row.packageName } ?: return row
    val sameVersion = current.versionCode == row.versionCode &&
      current.lastUpdatedTime == row.lastUpdatedTime && current.installedTime == row.installedTime
    return if (sameVersion) current else row
  }

  // A package can be disabled without changing any Room field. Keep these updates
  // behind the same writer gate, but don't advance the install/upgrade feedback key.
  val displayItems = snapshots.combine(displayChanges) { (state, rows), display ->
    if (state == writes.value && display.revision == displayChanges.value.revision) {
      Snapshot(rows, state.revision, state.replacements, display)
    } else {
      null
    }
  }.filterNotNull()
    .onEach { latest = it }
    .distinctUntilChanged { old, new ->
      old.revision == new.revision && old.display.revision == new.display.revision && areAppListItemsEquivalent(old.items, new.items)
    }

  // Only drop feedback after the renderer has classified this revision against its viewport.
  var displayedRevision = 0L
    private set

  fun onFeedbackHandled(revision: Long) {
    displayedRevision = maxOf(displayedRevision, revision)
  }

  fun beginWrite() {
    writes.update { it.copy(active = it.active + 1, replacements = it.replacements.filterValues { revision -> revision > displayedRevision }) }
  }

  fun endWrite(changed: Boolean, replacements: Set<String> = emptySet()) {
    // A replacement can change icons or package state even with identical Room fields.
    writes.update {
      val revision = if (changed) it.revision + 1 else it.revision
      Writes(it.active - 1, it.completed + 1, revision, it.replacements + replacements.associateWith { revision })
    }
  }
}

private fun areAppListItemsEquivalent(old: List<AppListEntry>, new: List<AppListEntry>): Boolean {
  if (old === new) return true
  return old.size == new.size && old.indices.all { index ->
    val oldItem = old[index]
    val newItem = new[index]
    oldItem.packageName == newItem.packageName &&
      oldItem.label == newItem.label &&
      oldItem.versionName == newItem.versionName &&
      oldItem.versionCode == newItem.versionCode &&
      oldItem.installedTime == newItem.installedTime &&
      oldItem.lastUpdatedTime == newItem.lastUpdatedTime &&
      oldItem.isSystem == newItem.isSystem &&
      oldItem.abi == newItem.abi &&
      oldItem.targetApi == newItem.targetApi &&
      oldItem.variant == newItem.variant
  }
}
