package com.absinthe.libchecker.domain.statistics.reference.presentation

import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceLoadingState
import com.absinthe.libchecker.domain.statistics.reference.model.ReferenceRow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

/** The host owns inventory access and the index. Each completed scan has its own result identity. */
interface ReferenceComputation {
  interface Result {
    val rows: List<ReferenceRow>
  }

  val libReference: StateFlow<Result?>
  val applicationRevision: StateFlow<Long>
  var temporaryOptions: Int?
  fun refreshChangedApplications()
  fun compute()
  fun match()
  fun invalidateRules()
  fun releaseIndex()

  fun interface Factory {
    fun create(scope: CoroutineScope, updateLoadingState: (LibReferenceLoadingState) -> Unit): ReferenceComputation
  }
}
