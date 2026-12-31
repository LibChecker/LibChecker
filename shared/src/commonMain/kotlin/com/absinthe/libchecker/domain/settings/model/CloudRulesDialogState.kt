package com.absinthe.libchecker.domain.settings.model

sealed interface CloudRulesDialogState {
  data object Loading : CloudRulesDialogState
  data class Error(val localVersion: Int?) : CloudRulesDialogState

  data class Content(
    val localVersion: Int,
    val remoteVersion: Int,
    val updateAvailable: Boolean
  ) : CloudRulesDialogState
}

sealed interface CloudRulesDialogAction {
  data object Retry : CloudRulesDialogAction
  data object Update : CloudRulesDialogAction
}

fun cloudRulesDialogState(localVersion: Int, remoteVersion: Int): CloudRulesDialogState.Content {
  return CloudRulesDialogState.Content(
    localVersion = localVersion,
    remoteVersion = remoteVersion,
    updateAvailable = localVersion < remoteVersion
  )
}
