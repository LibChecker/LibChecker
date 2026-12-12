package com.absinthe.libchecker.domain.app.detail.action

import android.content.pm.ApplicationInfo
import com.absinthe.libchecker.domain.app.model.AppInstallSource
import com.absinthe.libchecker.utils.dex.DexOptimizationReader.DexFileOptimizationInfo

data class AppInstallSourceDetails(
  val installSource: AppInstallSource?,
  val installedTime: AppInstalledTimeDisplayData?,
  val dexoptInfo: DexFileOptimizationInfo?,
  val isPreinstalled: Boolean = false
)

// MATCH_UNINSTALLED_PACKAGES can return a system APK that is absent for this user.
internal fun ApplicationInfo.isInstalledForCurrentUser(): Boolean = flags and ApplicationInfo.FLAG_INSTALLED != 0

internal fun ApplicationInfo.isFactorySystemApp(): Boolean {
  return flags and ApplicationInfo.FLAG_SYSTEM != 0 && flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0
}

data class AppInstalledTimeDisplayData(
  val firstInstalledTime: String,
  val lastUpdatedTime: String
)
