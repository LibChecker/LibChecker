package com.absinthe.libchecker.constant

import java.util.Locale

object URLManager {
  const val PLAY_STORE_DETAIL_PAGE = UpdateLinks.PLAY_STORE_DETAIL_PAGE

  const val GITHUB_HOST = "https://github.com/"
  const val GITHUB_REPO_PAGE = UpdateLinks.GITHUB_REPO_PAGE
  const val FDROID_PAGE = UpdateLinks.FDROID_PAGE
  const val SHIZUKU_DOWNLOAD = "https://shizuku.rikka.app/download/"

  const val DOCS_PAGE = "https://absinthe.life/LibChecker-Docs"
  const val CROWDIN_PAGE = "https://crowdin.com/project/libchecker"
  const val WEBUI_PAGE = "https://lc.absinthe.life"

  const val TELEGRAM_GROUP = "https://t.me/libcheckerr"
  const val TELEGRAM_RELEASES = UpdateLinks.TELEGRAM_RELEASES

  val ANDROID_DEV_HOST = if ("CN".equals(Locale.getDefault().country)) "android.google.cn" else "android.com"
  val ANDROID_DEV_MANIFEST_APPLICATION = "https://developer.$ANDROID_DEV_HOST/guide/topics/manifest/application-element"
}
