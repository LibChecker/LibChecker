package com.absinthe.libchecker.domain.app.list.usecase

import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_BUILD_UPDATE_PLAN
import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.app.list.model.AppListRenderState
import com.absinthe.libchecker.domain.app.list.presentation.AppListUiState
import com.absinthe.libchecker.domain.app.list.stableAppListItemIdForKey
import com.absinthe.libchecker.utils.traceSection

internal class BuildAppListUpdatePlanUseCase {
  operator fun invoke(
    currentItems: List<AppListEntry>,
    appliedRows: AppListRenderState,
    next: AppListUiState.Content,
    handledRevision: Long
  ): Plan = traceSection(TRACE_APP_LIST_BUILD_UPDATE_PLAN) {
    val removed = currentItems.indices.filter { currentItems[it].packageName !in next.backingPackageNames }
    val existing = currentItems.mapTo(mutableSetOf()) { it.packageName }
    Plan(
      removedPositions = removed,
      replacementPositions = if (next.replacements.isEmpty()) {
        emptyList()
      } else {
        next.items.indices.filter { (next.replacements[next.items[it].packageName] ?: 0L) > handledRevision }
      },
      particleRemovalItemIds = removed.map { stableAppListItemIdForKey(currentItems[it].packageName) },
      changedRows = appliedRows.changedRows(next.items, next.items.indices, next.rows, existing)
    )
  }

  data class Plan(
    val removedPositions: List<Int>,
    val replacementPositions: List<Int>,
    val particleRemovalItemIds: List<Long>,
    val changedRows: List<Int>
  )
}
