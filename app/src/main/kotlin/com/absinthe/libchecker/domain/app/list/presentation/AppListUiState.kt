package com.absinthe.libchecker.domain.app.list.presentation

import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.domain.app.list.model.AppListRenderState

internal sealed interface AppListUiState {
  data object Loading : AppListUiState
  data class Initializing(val progress: Int) : AppListUiState
  data object PermissionRequired : AppListUiState

  // Identity avoids comparing thousands of rows on the main thread when StateFlow publishes.
  class Content(
    val generation: Long,
    val revision: Long,
    val items: List<AppListEntry>,
    val backingPackageNames: Set<String>,
    val rows: AppListRenderState,
    val preparedCount: Int,
    val replacements: Map<String, Long> = emptyMap()
  ) : AppListUiState {
    fun withRows(rows: AppListRenderState, preparedCount: Int) = Content(generation, revision, items, backingPackageNames, rows, preparedCount, replacements)
  }
}
