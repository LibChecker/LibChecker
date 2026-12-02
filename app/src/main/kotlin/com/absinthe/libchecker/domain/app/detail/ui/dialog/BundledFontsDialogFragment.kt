package com.absinthe.libchecker.domain.app.detail.ui.dialog

import android.content.pm.PackageInfo
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.domain.app.detail.model.BundledFontPreviewSession
import com.absinthe.libchecker.domain.app.detail.ui.view.BundledFontsBottomSheetView
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.koin.android.ext.android.get

class BundledFontsDialogFragment : PackageFeatureDialogFragment<BundledFontsBottomSheetView>() {
  private var previewJob: Job? = null

  override fun initRootView() = BundledFontsBottomSheetView(requireContext())

  override fun init() {
    maxPeekHeightPercentage = 0.72f
  }

  override suspend fun bindPackage(packageInfo: PackageInfo): Boolean {
    previewJob?.cancel()
    val entries = viewModel.awaitBundledFonts(packageInfo)
    if (entries.isEmpty()) return false
    previewJob = viewLifecycleOwner.lifecycleScope.launch {
      val session = get<BundledFontPreviewSession>()
      try {
        coroutineScope {
          root.bind(entries, this, session::load)
          awaitCancellation()
        }
      } finally {
        session.close()
      }
    }
    return true
  }
}
