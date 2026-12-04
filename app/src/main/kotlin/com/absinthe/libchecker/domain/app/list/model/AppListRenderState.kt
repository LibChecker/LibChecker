package com.absinthe.libchecker.domain.app.list.model

import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.database.entity.LCItem

data class AppListRenderState(
  val pendingIcons: Map<String, AppListItemIconDisplay> = emptyMap(),
  val itemViewStates: Map<String, AppListItemViewState> = emptyMap(),
  val itemChips: Map<String, List<String>> = emptyMap(),
  val fallbackDisplayOptions: Int = AdvancedOptions.DEFAULT_OPTIONS,
  val highlightText: String = ""
) {

  fun iconFor(packageName: String): AppListItemIconDisplay? = itemViewStates[packageName]?.icon ?: pendingIcons[packageName]

  internal fun changedRows(
    items: List<LCItem>,
    positions: IntRange,
    updated: Map<String, AppListItemViewState>,
    existingPackages: Set<String>? = null
  ): List<Int> {
    return positions.filter { position ->
      val name = items[position].packageName
      // DiffUtil binds inserted rows with their initial state and owns their animation.
      if (existingPackages != null && name !in existingPackages) return@filter false
      val next = updated[name] ?: return@filter false
      val previous = itemViewStates[name]
      previous !== next && previous?.hasSameDisplay(next) != true
    }
  }

  // Keep already rendered metadata visible until the deferred rows are ready.
  internal fun retainPendingRows(
    previous: AppListRenderState,
    pendingPackages: Sequence<String>
  ): AppListRenderState {
    if (previous.itemViewStates.isEmpty()) return this
    val rows = itemViewStates.toMutableMap()
    for (name in pendingPackages) {
      previous.itemViewStates[name]?.let { rows[name] = it }
    }
    return copy(itemViewStates = rows)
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
