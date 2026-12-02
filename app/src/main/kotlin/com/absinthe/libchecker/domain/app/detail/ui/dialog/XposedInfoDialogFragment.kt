package com.absinthe.libchecker.domain.app.detail.ui.dialog

import android.content.pm.PackageInfo
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.feature.xposedFeatureDialogSpec
import com.absinthe.libchecker.domain.app.detail.model.XposedInfoAction
import com.absinthe.libchecker.domain.app.detail.ui.FeaturesDialog
import com.absinthe.libchecker.domain.app.detail.ui.view.XposedInfoBottomSheetView
import com.absinthe.libchecker.utils.Toasty

class XposedInfoDialogFragment : PackageFeatureDialogFragment<XposedInfoBottomSheetView>() {

  override fun initRootView(): XposedInfoBottomSheetView {
    return XposedInfoBottomSheetView(requireContext())
  }

  override fun init() {
    maxPeekHeightPercentage = 0.67f
  }

  override suspend fun bindPackage(packageInfo: PackageInfo): Boolean {
    val display = viewModel.getXposedInfoBottomSheetDisplay(packageInfo)
    if (display == null) {
      FeaturesDialog.show(requireContext(), xposedFeatureDialogSpec())
      return false
    }
    root.bind(display) { action ->
      if (canActOnDisplayedPackage) {
        when (action) {
          is XposedInfoAction.OpenSettings -> openXposedSettings(action)
        }
      }
    }
    return true
  }

  private fun openXposedSettings(action: XposedInfoAction.OpenSettings) {
    val activity = activity ?: return
    val settingsIntent = action.intent ?: run {
      Toasty.showShort(activity, R.string.toast_cant_open_app)
      return
    }
    runCatching {
      activity.startActivity(settingsIntent)
    }.onFailure {
      Toasty.showShort(activity, it.message.toString())
    }
  }
}
