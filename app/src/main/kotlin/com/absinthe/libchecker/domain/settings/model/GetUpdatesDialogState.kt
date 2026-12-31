package com.absinthe.libchecker.domain.settings.model

data class GetUpdatesDialogState(
  val items: List<GetUpdatesItem>
) {
  companion object {
    fun create(inAppEnabled: Boolean) = GetUpdatesDialogState(
      GetUpdatesItem.entries.filter { inAppEnabled || it != GetUpdatesItem.IN_APP }
    )
  }
}
