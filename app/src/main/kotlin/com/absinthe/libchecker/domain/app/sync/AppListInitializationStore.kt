package com.absinthe.libchecker.domain.app.sync

internal interface AppListInitializationStore {
  var hasInitializedList: Boolean
  val needsHarmonyInitialization: Boolean
  fun markHarmonyInitialized()
}
