package com.absinthe.libchecker.domain.app.detail.ui.controller

import android.content.pm.PackageInfo
import android.graphics.drawable.Drawable
import androidx.fragment.app.FragmentActivity
import com.absinthe.libchecker.domain.app.detail.feature.AppDetailFeatureAction
import com.absinthe.libchecker.domain.app.detail.feature.AppDetailFeatureIcon
import com.absinthe.libchecker.domain.app.detail.feature.AppDetailFeatureItemData
import com.absinthe.libchecker.domain.app.detail.feature.toDialogSpec
import com.absinthe.libchecker.domain.app.detail.model.AppIconItem
import com.absinthe.libchecker.domain.app.detail.model.DetailFeatureItem
import com.absinthe.libchecker.domain.app.detail.model.FeatureItem
import com.absinthe.libchecker.domain.app.detail.model.FeatureItemIcon
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.FeaturesDialog
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppInformationDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.XposedInfoDialogFragment
import com.absinthe.libchecker.domain.app.model.VersionedFeature
import com.absinthe.libchecker.utils.OsUtils

class DetailFeatureController(
  private val activity: FragmentActivity,
  private val viewModel: DetailViewModel,
  private val packageInfo: () -> PackageInfo,
  private val apkAnalyticsMode: () -> Boolean,
  private val appIcons: () -> List<AppIconItem>,
  private val appIconDrawables: (List<AppIconItem>) -> List<Drawable>
) {

  fun build(feature: VersionedFeature, currentFeatureCount: Int): DetailFeatureItem? {
    val itemData = viewModel.buildAppDetailFeatureItem(
      feature = feature,
      currentFeatureCount = currentFeatureCount,
      apkAnalyticsMode = apkAnalyticsMode(),
      canShowInstallSource = viewModel.isInstalledTarget,
      canShowAppIcons = OsUtils.atLeastT()
    ) ?: return null

    return DetailFeatureItem(
      item = buildFeatureItem(itemData) ?: return null,
      position = itemData.position
    )
  }

  fun onItemClick(item: FeatureItem) {
    when (val action = item.action) {
      is AppDetailFeatureAction.Dialog -> FeaturesDialog.show(activity, action.toDialogSpec())

      AppDetailFeatureAction.SplitApks -> FeaturesDialog.showSplitApksDialog(activity, viewModel.loadedPackageSource)

      AppDetailFeatureAction.XposedModule -> XposedInfoDialogFragment().showForSource(activity, viewModel.loadedPackageSource)

      AppDetailFeatureAction.AppInformation -> AppInformationDialogFragment().showForSource(activity, viewModel.loadedPackageSource)

      AppDetailFeatureAction.InstallSource -> if (viewModel.isInstalledTarget && viewModel.loadedPackageSource != null) {
        FeaturesDialog.showAppInstallSourceDialog(activity, packageInfo().packageName)
      }

      is AppDetailFeatureAction.AppIcons -> (item.icon as? FeatureItemIcon.Drawables)?.let {
        FeaturesDialog.showAppIconsDialog(activity, it.values, action.isFirstMonochrome)
      }
    }
  }

  private fun buildFeatureItem(itemData: AppDetailFeatureItemData): FeatureItem? {
    val icon = when (val icon = itemData.icon) {
      is AppDetailFeatureIcon.Resource -> FeatureItemIcon.Resource(icon.res, icon.tint)

      AppDetailFeatureIcon.AppIcons -> FeatureItemIcon.Drawables(
        appIconDrawables(appIcons()).takeIf { it.isNotEmpty() } ?: return null
      )
    }
    return FeatureItem(
      titleRes = itemData.titleRes,
      icon = icon,
      action = itemData.action
    )
  }
}
