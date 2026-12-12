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
          fallbackDisplayOptions != updated.fallbackDisplayOptions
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
    val sameOptions = previous.fallbackDisplayOptions == fallbackDisplayOptions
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
