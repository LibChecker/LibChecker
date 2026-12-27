package com.absinthe.libchecker.domain.app.sync

import kotlinx.coroutines.flow.StateFlow

internal interface AppListInitializationStore {
  val databaseRevision: StateFlow<Long>
  var hasInitializedList: Boolean

  fun markDisplayed(revision: Long) = synchronized(this) {
    if (databaseRevision.value == revision && !hasInitializedList) hasInitializedList = true
  }
}
