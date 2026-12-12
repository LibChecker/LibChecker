package com.absinthe.libchecker.domain.app.list.model

import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.database.entity.LCItem
import java.util.concurrent.ConcurrentHashMap

private const val ROW_DISPLAY_OPTIONS =
  AdvancedOptions.SHOW_ANDROID_VERSION or
    AdvancedOptions.SHOW_TARGET_API or
    AdvancedOptions.SHOW_MIN_API or
    AdvancedOptions.SHOW_COMPILE_API or
    AdvancedOptions.TINT_ABI_LABEL

data class AppListRenderState(
  val pendingIcons: Map<String, AppListItemIconDisplay> = emptyMap(),
  val itemViewStates: Map<String, AppListItemViewState> = emptyMap(),
  val itemChips: Map<String, List<String>> = emptyMap(),
  val fallbackDisplayOptions: Int = AdvancedOptions.DEFAULT_OPTIONS,
  val highlightText: String = ""
) {
  private val rowOptions = fallbackDisplayOptions and ROW_DISPLAY_OPTIONS

  fun iconFor(packageName: String): AppListItemIconDisplay? {
    val row = itemViewStates[packageName] ?: return pendingIcons[packageName]
    return row.icon
  }

  // A generation only fills missing positions until the final full merge. Keep
  // its original icons as fallbacks rather than copying two maps on every scroll.
  internal fun appendViewport(
    items: List<LCItem>,
    positions: List<Int>,
    updates: Map<String, AppListItemViewState>
  ): AppListRenderState {
    if (updates.isEmpty()) return this
    val previous = itemViewStates as? ViewportRows
    val journal = previous?.journal ?: ViewportJournal(itemViewStates, items.size)
    var count = previous?.count ?: 0
    for (position in positions) {
      val name = items[position].packageName
      val row = updates[name] ?: continue
      if (name in journal.initial || journal.added.putIfAbsent(name, IndexedValue(count, row)) != null) continue
      journal.positions[count++] = position
    }
    if (count == (previous?.count ?: 0)) return this
    return copy(itemViewStates = ViewportRows(journal, count))
  }

  // StateFlow or a cancelled renderer can skip intermediate windows. Use the
  // last applied prefix, not just the positions in the latest emission.
  internal fun changedSince(previous: AppListRenderState, items: List<LCItem>): List<Int> {
    val next = itemViewStates as? ViewportRows
    if (next != null) {
      val applied = previous.itemViewStates as? ViewportRows
      val start = when {
        previous.itemViewStates === next.journal.initial -> 0
        applied != null && applied.journal === next.journal -> applied.count
        else -> -1
      }
      if (start in 0..next.count) return (start until next.count).map { next.journal.positions[it] }
    }
    return previous.changedRows(items, items.indices, this)
  }

  internal fun changedRows(
    items: List<LCItem>,
    positions: IntRange,
    updated: AppListRenderState,
    existingPackages: Set<String>? = null
  ): List<Int> {
    return positions.filter { position ->
      val name = items[position].packageName
      // DiffUtil binds inserted rows with their initial state and owns their animation.
      if (existingPackages != null && name !in existingPackages) return@filter false
      val next = updated.itemViewStates[name]
      val previous = itemViewStates[name]
      if (next == null) {
        // A restored or jumped-to row can be visible outside the prepared window.
        return@filter previous != null || pendingIcons[name]?.key != updated.pendingIcons[name]?.key ||
          rowOptions != updated.rowOptions
      }
      previous !== next && previous?.hasSameDisplay(next) != true
    }
  }

  // A display option or Room metadata change does not invalidate a verified icon.
  internal fun retainPendingRows(
    previous: AppListRenderState,
    sameInstallations: Sequence<LCItem>,
    sameItem: (LCItem) -> Boolean
  ): AppListRenderState {
    if (previous.itemViewStates.isEmpty() && previous.pendingIcons.isEmpty()) return this
    val sameOptions = previous.rowOptions == rowOptions
    val rows = itemViewStates.toMutableMap()
    val icons = pendingIcons.toMutableMap()
    for (item in sameInstallations) {
      val name = item.packageName
      val row = previous.itemViewStates[name]
      if (row != null && sameOptions && sameItem(item)) {
        rows[name] = row
      } else if (name !in icons) {
        previous.iconFor(name)?.let { icons[name] = it }
      }
    }
    return copy(itemViewStates = rows, pendingIcons = icons)
  }

  fun mergeItemViewStates(
    itemViewStates: Map<String, AppListItemViewState>
  ): AppListRenderState {
    if (itemViewStates.isEmpty()) {
      return this
    }
    return copy(
      itemViewStates = this.itemViewStates + itemViewStates,
      pendingIcons = pendingIcons - itemViewStates.keys
    )
  }
}

// One main-thread writer, concurrent readers. Published snapshots only expose
// their fixed prefix; neither old maps nor chains of render states are retained.
private class ViewportJournal(val initial: Map<String, AppListItemViewState>, capacity: Int) {
  val positions = IntArray(capacity)
  val added = ConcurrentHashMap<String, IndexedValue<AppListItemViewState>>()
}

private class ViewportRows(val journal: ViewportJournal, val count: Int) : AbstractMap<String, AppListItemViewState>() {
  override val size get() = journal.initial.size + count

  override fun get(key: String): AppListItemViewState? = journal.initial[key] ?: journal.added[key]?.takeIf { it.index < count }?.value

  override fun containsKey(key: String) = get(key) != null

  override val entries: Set<Map.Entry<String, AppListItemViewState>>
    get() = buildMap {
      putAll(journal.initial)
      for ((name, row) in journal.added) {
        if (row.index < count) put(name, row.value)
      }
    }.entries
}
