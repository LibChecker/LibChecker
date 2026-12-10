package com.absinthe.libchecker.domain.app.detail.presentation

import android.content.pm.PackageInfo
import kotlinx.coroutines.flow.StateFlow

interface DetailSessionAccess {
  val packageInfoStateFlow: StateFlow<PackageInfo?>
  val analysisId: Long
  val isInstalledTarget: Boolean
  suspend fun <T> readPackage(info: PackageInfo, read: suspend () -> T): T
}
