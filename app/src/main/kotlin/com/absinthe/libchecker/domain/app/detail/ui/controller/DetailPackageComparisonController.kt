package com.absinthe.libchecker.domain.app.detail.ui.controller

import android.content.pm.PackageInfo
import androidx.fragment.app.FragmentActivity
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.DetailToolbarController
import com.absinthe.libchecker.domain.snapshot.detail.ui.launchSnapshotDetail
import com.absinthe.libchecker.utils.Toasty
import com.absinthe.libchecker.utils.UiUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class DetailPackageComparisonController(
  private val activity: FragmentActivity,
  private val viewModel: DetailViewModel,
  private val toolbarController: DetailToolbarController,
  private val coroutineScope: CoroutineScope,
  private val currentUiGeneration: () -> Int
) {

  fun setupIfAvailable(packageName: String, uiGeneration: Int) {
    coroutineScope.launch {
      if (!viewModel.isInstalledAppComparisonAvailable(packageName)) {
        return@launch
      }
      if (uiGeneration != currentUiGeneration()) {
        return@launch
      }
      toolbarController.addCompareAction {
        if (uiGeneration == currentUiGeneration()) compareWithInstalledPackage(packageName)
      }
    }
  }

  private fun compareWithInstalledPackage(packageName: String) {
    coroutineScope.launch {
      val owner = currentUiGeneration()
      val basePackage = viewModel.loadInstalledAppComparisonPackage(packageName)
      if (owner != currentUiGeneration()) return@launch
      if (basePackage == null) {
        Toasty.showLong(activity, R.string.toast_cant_open_app)
        return@launch
      }
      navigateToSnapshotDetailPage(basePackage, viewModel.packageInfo)
    }
  }

  private fun navigateToSnapshotDetailPage(basePackage: PackageInfo, analysisPackage: PackageInfo) {
    coroutineScope.launch(Dispatchers.Main) {
      val dialog = UiUtils.createLoadingDialog(activity)
      dialog.show()
      val diff = try {
        viewModel.buildPackageComparisonSnapshotItem(basePackage, analysisPackage)
      } finally {
        dialog.dismiss()
      }

      activity.launchSnapshotDetail(activity, diff)
    }
  }
}
