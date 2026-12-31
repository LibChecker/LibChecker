package com.absinthe.libchecker.domain.settings.model

import com.absinthe.libchecker.constant.URLManager

enum class GetUpdatesItem(val action: GetUpdatesAction) {
  GITHUB(GetUpdatesAction.OpenUri(URLManager.GITHUB_REPO_PAGE)),
  GOOGLE_PLAY(GetUpdatesAction.OpenUri(URLManager.PLAY_STORE_DETAIL_PAGE)),
  TELEGRAM(GetUpdatesAction.OpenUri(URLManager.TELEGRAM_RELEASES)),
  FDROID(GetUpdatesAction.OpenUri(URLManager.FDROID_PAGE)),
  IN_APP(GetUpdatesAction.OpenInAppUpdate)
}

sealed interface GetUpdatesAction {
  data class OpenUri(val uri: String) : GetUpdatesAction
  data object OpenInAppUpdate : GetUpdatesAction
}
