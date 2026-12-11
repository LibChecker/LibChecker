package com.absinthe.libchecker.domain.app.sync

import kotlinx.coroutines.flow.StateFlow

internal interface AppListInitializationStore {
  val databaseRevision: StateFlow<Long>
  var hasInitializedList: Boolean
  val needsHarmonyInitialization: Boolean
  fun markHarmonyInitialized()

  fun markDisplayed(revision: Long) = synchronized(this) {
    if (databaseRevision.value == revision && !hasInitializedList) hasInitializedList = true
  }
}
