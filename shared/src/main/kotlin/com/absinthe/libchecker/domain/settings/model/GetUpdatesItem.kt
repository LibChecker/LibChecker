package com.absinthe.libchecker.domain.settings.model

import com.absinthe.libchecker.constant.UpdateLinks

enum class GetUpdatesItem(val action: GetUpdatesAction) {
  GITHUB(GetUpdatesAction.OpenUri(UpdateLinks.GITHUB_REPO_PAGE)),
  GOOGLE_PLAY(GetUpdatesAction.OpenUri(UpdateLinks.PLAY_STORE_DETAIL_PAGE)),
  TELEGRAM(GetUpdatesAction.OpenUri(UpdateLinks.TELEGRAM_RELEASES)),
  FDROID(GetUpdatesAction.OpenUri(UpdateLinks.FDROID_PAGE)),
  IN_APP(GetUpdatesAction.OpenInAppUpdate)
}

sealed interface GetUpdatesAction {
  data class OpenUri(val uri: String) : GetUpdatesAction
  data object OpenInAppUpdate : GetUpdatesAction
}
