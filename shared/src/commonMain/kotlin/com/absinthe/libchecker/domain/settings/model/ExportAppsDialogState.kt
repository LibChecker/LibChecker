package com.absinthe.libchecker.domain.settings.model

sealed interface ExportAppsDialogState {
  data object Ready : ExportAppsDialogState
  data object Preparing : ExportAppsDialogState

  data class Exporting(
    val progress: Int,
    val canCancel: Boolean = true
  ) : ExportAppsDialogState

  data object Cancelling : ExportAppsDialogState
  data class Done(val count: Int, val partial: Int) : ExportAppsDialogState
  data class Incomplete(val reason: String?, val empty: Boolean) : ExportAppsDialogState
}

sealed interface ExportAppsDialogAction {
  data object PrimaryButtonClick : ExportAppsDialogAction
}
