package com.absinthe.libchecker.domain.app.detail.header

import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable

data class ArchiveHeaderIdentity(val label: String, val icon: Drawable?, val resourcesApp: ApplicationInfo?)

data class AppDetailHeaderTitleData(
  val packageName: String,
  val appName: String?,
  val title: String,
  val versionInfo: String,
  val isAppInfoAvailable: Boolean,
  val archiveIdentity: ArchiveHeaderIdentity? = null
)
