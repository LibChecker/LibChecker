package com.absinthe.libchecker.domain.app.detail.model

import androidx.annotation.DrawableRes
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.detail.action.AppInstalledTimeDisplayData
import com.absinthe.libchecker.domain.app.detail.related.RelatedAppDisplayData
import com.absinthe.libchecker.utils.dex.DexOptimizationReader.DexFileOptimizationInfo

data class AppInstallSourceBottomSheetDisplay(
  val originatingApp: AppInstallSourceItemDisplay?,
  val installingApp: AppInstallSourceItemDisplay?,
  val installedTime: AppInstalledTimeDisplayData?,
  val dexoptInfo: DexFileOptimizationInfo?
)

data class AppInstallSourceItemDisplay(
  val title: String,
  val content: AppInstallSourceItemContent,
  val contentDescription: String,
  val action: AppInstallSourceAction?
)

sealed interface AppInstallSourceItemContent {
  data class Status(
    @DrawableRes val iconRes: Int?,
    val label: String,
    val description: String? = null
  ) : AppInstallSourceItemContent

  data class RelatedApp(
    val data: RelatedAppDisplayData
  ) : AppInstallSourceItemContent

  data class ShizukuPrompt(
    val name: String,
    val usage: String,
    val detail: String
  ) : AppInstallSourceItemContent
}

enum class AppInstallSourceRequesterAccess {
  Unsupported,
  Available,
  ShizukuNotRunning,
  ShizukuLowVersion,
  ShizukuPermissionDenied
}

sealed interface AppInstallSourceAction {
  data class OpenApp(
    val item: LCItem
  ) : AppInstallSourceAction

  data object RequestShizukuPermission : AppInstallSourceAction
}
