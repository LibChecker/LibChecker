package com.absinthe.libchecker.domain.app.detail.action

import android.content.Context
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceAction
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceBottomSheetDisplay
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceItemContent
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceItemDisplay
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceRequesterAccess
import com.absinthe.libchecker.domain.app.detail.related.RelatedAppDisplayData
import com.absinthe.libchecker.domain.app.list.model.buildAppListItemDescription

fun buildAppInstallSourceBottomSheetDisplay(
  context: Context,
  request: AppInstallSourceDisplayRequest
): AppInstallSourceBottomSheetDisplay {
  return buildAppInstallSourceBottomSheetDisplay(request, context.displayStrings())
}

data class AppInstallSourceDisplayRequest(
  val details: AppInstallSourceDetails,
  val originatingApp: RelatedAppDisplayData?,
  val installingApp: RelatedAppDisplayData?,
  val requesterAccess: AppInstallSourceRequesterAccess
)

private fun Context.displayStrings(): AppInstallSourceDisplayStrings {
  return AppInstallSourceDisplayStrings(
    originatingTitle = getString(R.string.lib_detail_app_install_source_originating_package),
    installingTitle = getString(R.string.lib_detail_app_install_source_installing_package),
    preinstalledAppName = getString(R.string.snapshot_preinstalled_app),
    preinstalledDescription = getString(R.string.lib_detail_app_install_source_preinstalled_detail),
    unknownAppName = getString(R.string.lib_detail_app_install_source_empty),
    unknownPackageDescription = getString(R.string.lib_detail_app_install_source_empty_detail),
    shizukuUsage = getString(R.string.lib_detail_app_install_source_shizuku_usage),
    shizukuPrompts = mapOf(
      AppInstallSourceRequesterAccess.ShizukuNotRunning to ShizukuPromptStrings(
        appName = getString(R.string.lib_detail_app_install_source_shizuku_unavailable),
        detail = getString(R.string.lib_detail_app_install_source_shizuku_unavailable_detail)
      ),
      AppInstallSourceRequesterAccess.ShizukuLowVersion to ShizukuPromptStrings(
        appName = getString(R.string.lib_detail_app_install_source_shizuku_api_too_old),
        detail = getString(R.string.lib_detail_app_install_source_shizuku_api_too_old_detail)
      ),
      AppInstallSourceRequesterAccess.ShizukuPermissionDenied to ShizukuPromptStrings(
        appName = getString(R.string.lib_detail_app_install_source_shizuku_permission_not_granted),
        detail = getString(R.string.lib_detail_app_install_source_shizuku_permission_not_granted_detail)
      )
    )
  )
}

internal data class AppInstallSourceDisplayStrings(
  val originatingTitle: String,
  val installingTitle: String,
  val preinstalledAppName: String,
  val preinstalledDescription: String,
  val unknownAppName: String,
  val unknownPackageDescription: String,
  val shizukuUsage: String,
  val shizukuPrompts: Map<AppInstallSourceRequesterAccess, ShizukuPromptStrings>
)

internal data class ShizukuPromptStrings(
  val appName: String,
  val detail: String
)

internal fun buildAppInstallSourceBottomSheetDisplay(
  request: AppInstallSourceDisplayRequest,
  strings: AppInstallSourceDisplayStrings
): AppInstallSourceBottomSheetDisplay {
  val installSource = request.details.installSource
  val originatingApp = installSource?.let {
    when (request.requesterAccess) {
      AppInstallSourceRequesterAccess.Unsupported -> null

      AppInstallSourceRequesterAccess.Available -> if (it.originatingPackageName.isNullOrBlank()) {
        strings.unknownSource(strings.originatingTitle)
      } else {
        request.originatingApp?.let { app -> buildPackageItemDisplay(strings.originatingTitle, app) }
      }

      else -> buildShizukuPromptDisplay(
        title = strings.originatingTitle,
        requesterAccess = request.requesterAccess,
        strings = strings
      )
    }
  }
  val installer = installSource?.installingPackageName?.takeIf(String::isNotBlank)
  val installingApp = when {
    installSource == null -> null

    installer != null && request.installingApp?.packageInfo != null -> buildPackageItemDisplay(strings.installingTitle, request.installingApp)

    installer != null -> buildStatusDisplay(
      strings.installingTitle,
      AppInstallSourceItemContent.Status(R.drawable.ic_install_source_unknown, installer)
    )

    request.details.isPreinstalled -> buildStatusDisplay(
      strings.installingTitle,
      AppInstallSourceItemContent.Status(
        com.absinthe.lc.rulesbundle.R.drawable.ic_lib_android,
        strings.preinstalledAppName,
        strings.preinstalledDescription
      )
    )

    else -> strings.unknownSource(strings.installingTitle)
  }
  return AppInstallSourceBottomSheetDisplay(
    originatingApp = originatingApp,
    installingApp = installingApp,
    installedTime = request.details.installedTime,
    dexoptInfo = request.details.dexoptInfo
  )
}

private fun AppInstallSourceDisplayStrings.unknownSource(title: String): AppInstallSourceItemDisplay {
  return buildStatusDisplay(title, AppInstallSourceItemContent.Status(null, unknownAppName, unknownPackageDescription))
}

private fun buildStatusDisplay(title: String, status: AppInstallSourceItemContent.Status): AppInstallSourceItemDisplay {
  return AppInstallSourceItemDisplay(
    title = title,
    content = status,
    contentDescription = buildAppListItemDescription(title, status.label, status.description),
    action = null
  )
}

private fun buildPackageItemDisplay(title: String, data: RelatedAppDisplayData): AppInstallSourceItemDisplay {
  return AppInstallSourceItemDisplay(
    title = title,
    content = AppInstallSourceItemContent.RelatedApp(data),
    contentDescription = buildAppListItemDescription(
      title,
      data.label,
      data.packageName,
      data.versionInfo,
      data.abiInfo
    ),
    action = AppInstallSourceAction.OpenApp(data.item)
  )
}

private fun buildShizukuPromptDisplay(
  title: String,
  requesterAccess: AppInstallSourceRequesterAccess,
  strings: AppInstallSourceDisplayStrings
): AppInstallSourceItemDisplay {
  val prompt = checkNotNull(strings.shizukuPrompts[requesterAccess]) {
    "Shizuku prompt strings are required for $requesterAccess."
  }
  return AppInstallSourceItemDisplay(
    title = title,
    content = AppInstallSourceItemContent.ShizukuPrompt(prompt.appName, strings.shizukuUsage, prompt.detail),
    contentDescription = buildAppListItemDescription(
      title,
      prompt.appName,
      strings.shizukuUsage,
      prompt.detail
    ),
    action = if (requesterAccess == AppInstallSourceRequesterAccess.ShizukuPermissionDenied) {
      AppInstallSourceAction.RequestShizukuPermission
    } else {
      null
    }
  )
}
