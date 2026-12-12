package com.absinthe.libchecker.domain.app.detail.ui.dialog

import androidx.core.view.isInvisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceAction
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceRequesterAccess
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel.AppInstallSourceDetailsResult
import com.absinthe.libchecker.domain.app.detail.ui.view.AppInstallSourceBottomSheetView
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.ui.navigation.launchDetailPage
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.ShizukuManager
import com.absinthe.libchecker.utils.ShizukuManager.Availability
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.activityViewModel

class AppInstallSourceBSDFragment : BaseBottomSheetViewDialogFragment<AppInstallSourceBottomSheetView>() {

  private val viewModel: DetailViewModel by activityViewModel()
  private val packageName by lazy { arguments?.getString(EXTRA_PACKAGE_NAME) }
  private var binderReceivedHandle: ShizukuManager.ListenerHandle? = null
  private var permissionResultHandle: ShizukuManager.ListenerHandle? = null

  override fun initRootView(): AppInstallSourceBottomSheetView {
    return AppInstallSourceBottomSheetView(requireContext())
  }

  override fun init() {
    maxPeekHeightPercentage = 0.67f
    if (packageName == null) {
      return
    }
    viewLifecycleOwner.lifecycleScope.launch {
      viewModel.appInstallSourceDetailsResults.collect(::handleAppInstallSourceDetailsResult)
    }
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        // Returning to a reference can replace the target without pausing the host.
        viewModel.packageInfoStateFlow.collect { loadAppInstallSourceDisplay() }
      }
    }
    if (OsUtils.atLeastP()) registerBinderReceivedRefresh()
  }

  private fun handleAppInstallSourceDetailsResult(loadResult: AppInstallSourceDetailsResult) {
    if (loadResult.analysisId != viewModel.analysisId || loadResult.packageName != packageName) {
      return
    }
    val display = loadResult.display ?: return dismissAllowingStateLoss()
    val boundId = loadResult.analysisId
    root.bind(display) { action ->
      if (boundId == viewModel.analysisId && viewModel.loadedPackageSource == packageName) handleAction(action)
    }
    root.isInvisible = false
  }

  private fun handleAction(action: AppInstallSourceAction) {
    when (action) {
      is AppInstallSourceAction.OpenApp -> {
        val hostActivity = activity ?: return
        dismiss()
        hostActivity.launchDetailPage(action.item)
      }

      AppInstallSourceAction.RequestShizukuPermission -> {
        registerPermissionResultRefresh()
        ShizukuManager.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
      }
    }
  }

  override fun onDestroyView() {
    binderReceivedHandle?.close()
    permissionResultHandle?.close()
    binderReceivedHandle = null
    permissionResultHandle = null
    super.onDestroyView()
  }

  private fun registerBinderReceivedRefresh() {
    binderReceivedHandle?.close()
    binderReceivedHandle = ShizukuManager.registerBinderReceivedListener {
      refreshShizukuDependentViews()
    }
  }

  private fun registerPermissionResultRefresh() {
    permissionResultHandle?.close()
    permissionResultHandle = ShizukuManager.registerRequestPermissionResultListener { _, _ ->
      permissionResultHandle?.close()
      permissionResultHandle = null
      refreshShizukuDependentViews()
    }
  }

  private fun refreshShizukuDependentViews() {
    if (isResumed && view != null) loadAppInstallSourceDisplay()
  }

  private fun loadAppInstallSourceDisplay() {
    val packageName = packageName ?: return
    if (!viewModel.isInstalledTarget || viewModel.requestedPackageSource != packageName) {
      root.isInvisible = true
      dismissAllowingStateLoss()
      return
    }
    if (viewModel.loadedPackageSource == null) {
      root.isInvisible = true
      return
    }
    viewModel.loadAppInstallSourceDetails(
      packageName = packageName,
      requesterAccess = if (OsUtils.atLeastR()) {
        ShizukuManager.getAvailability().toRequesterAccess()
      } else {
        AppInstallSourceRequesterAccess.Unsupported
      }
    )
  }

  companion object {
    private const val SHIZUKU_PERMISSION_REQUEST_CODE = 0
  }
}

private fun Availability.toRequesterAccess(): AppInstallSourceRequesterAccess {
  return when (this) {
    Availability.Available -> AppInstallSourceRequesterAccess.Available
    Availability.NotRunning -> AppInstallSourceRequesterAccess.ShizukuNotRunning
    Availability.LowVersion -> AppInstallSourceRequesterAccess.ShizukuLowVersion
    Availability.PermissionDenied -> AppInstallSourceRequesterAccess.ShizukuPermissionDenied
  }
}
