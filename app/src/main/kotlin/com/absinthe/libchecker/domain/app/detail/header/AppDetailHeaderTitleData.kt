package com.absinthe.libchecker.domain.app.detail.header

import android.graphics.drawable.Drawable

data class ArchiveHeaderIdentity(val label: String, val icon: Drawable?)

data class AppDetailHeaderTitleData(
  val packageName: String,
  val appName: String?,
  val title: String,
  val versionInfo: String,
  val isAppInfoAvailable: Boolean,
  val archiveIdentity: ArchiveHeaderIdentity? = null
)
