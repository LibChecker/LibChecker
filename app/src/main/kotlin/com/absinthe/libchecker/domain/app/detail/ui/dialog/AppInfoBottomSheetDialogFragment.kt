package com.absinthe.libchecker.domain.app.detail.ui.dialog

import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.model.AppInfoActionItem
import com.absinthe.libchecker.domain.app.detail.model.AppInfoBottomSheetAction
import com.absinthe.libchecker.domain.app.detail.model.AppInfoBottomSheetState
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.view.AppInfoBottomSheetView
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.utils.Toasty
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.activityViewModel

/**
 * <pre>
 * author : Absinthe
 * time : 2020/10/25
 * </pre>
 */
class AppInfoBottomSheetDialogFragment : BaseBottomSheetViewDialogFragment<AppInfoBottomSheetView>() {

  private val viewModel: DetailViewModel by activityViewModel()
  private val packageName by lazy { arguments?.getString(EXTRA_PACKAGE_NAME) }

  private val primaryActionController: AppInfoPrimaryActionController by lazy {
    AppInfoPrimaryActionController(
      fragment = this,
      viewModel = viewModel,
      coroutineScope = lifecycleScope,
      dismiss = ::dismiss
    )
  }

  override fun initRootView(): AppInfoBottomSheetView {
    return AppInfoBottomSheetView(requireContext())
  }

  override fun init() {
    maxPeekHeightPercentage = 0.67f
    root.bind(
      AppInfoBottomSheetState.Loading(packageName),
      ::handleAction
    )
    lifecycleScope.launch {
      val state = viewModel.getAppInfoBottomSheetState(packageName)
      root.bind(state, ::handleAction)
      primaryActionController.onContentLoaded(state)
    }
  }

  private fun handleAction(action: AppInfoBottomSheetAction) {
    when (action) {
      is AppInfoBottomSheetAction.Launch -> primaryActionController.launch(action)
      is AppInfoBottomSheetAction.OpenSettings -> primaryActionController.openSettings(action)
      is AppInfoBottomSheetAction.Share -> preparePackage(action.packageName, export = false)
      is AppInfoBottomSheetAction.Export -> preparePackage(action.packageName, export = true)
      is AppInfoBottomSheetAction.OpenExternal -> openAction(action.item)
    }
  }

  private fun preparePackage(packageName: String?, export: Boolean) {
    val context = context ?: return
    if (packageName == null || !viewModel.isPackageInfoAvailable() || viewModel.packageName() != packageName) return
    if (!viewModel.packageOperations.prepare(context.cacheDir, packageName, export)) {
      Toasty.showShort(context, R.string.package_operation_busy)
    }
  }

  private fun openAction(item: AppInfoActionItem) {
    runCatching {
      startActivity(item.intent)
    }.onFailure {
      context?.let { ctx ->
        Toasty.showShort(ctx, R.string.toast_cant_open_app)
      }
    }
    dismiss()
  }
}
