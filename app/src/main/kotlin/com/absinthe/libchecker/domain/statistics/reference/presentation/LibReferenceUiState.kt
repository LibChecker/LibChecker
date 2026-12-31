package com.absinthe.libchecker.domain.statistics.reference.presentation

import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceLoadingState
import com.absinthe.libchecker.domain.statistics.reference.model.ReferenceRow

internal data class LibReferenceUiState(
  val treemap: Boolean,
  val colorfulRuleIcon: Boolean,
  val loading: LibReferenceLoadingState? = LibReferenceLoadingState.Preparing,
  val searching: Boolean = false,
  val rows: Rows? = null
) {
  // The list and treemap share one result. Progress and appearance updates keep its identity.
  class Rows(val query: String, val references: List<ReferenceRow>) {
    // Search results stay individually selectable even when their reference count is small.
    val aggregateSmallReferences get() = query.isEmpty()
  }
}
