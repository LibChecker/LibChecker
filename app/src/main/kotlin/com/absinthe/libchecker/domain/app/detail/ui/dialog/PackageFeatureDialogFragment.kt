package com.absinthe.libchecker.domain.app.detail.ui.dialog

import android.content.pm.PackageInfo
import android.os.Bundle
import android.view.View
import androidx.core.view.isInvisible
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.view.app.IHeaderView
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.activityViewModel

abstract class PackageFeatureDialogFragment<T> : BaseBottomSheetViewDialogFragment<T>() where T : View, T : IHeaderView {
  protected val viewModel: DetailViewModel by activityViewModel()
  private val source: String? get() = arguments?.getString(ARG_SOURCE)
  private var displayedPackage: PackageInfo? = null

  protected val canActOnDisplayedPackage: Boolean
    get() = displayedPackage != null && displayedPackage === viewModel.packageInfoStateFlow.value && source == viewModel.loadedPackageSource

  internal fun showForSource(activity: FragmentActivity, source: String?) {
    if (source == null) return
    val manager = activity.supportFragmentManager
    val tag = javaClass.name
    if (!manager.isStateSaved && manager.findFragmentByTag(tag) == null) {
      arguments = (arguments ?: Bundle()).apply { putString(ARG_SOURCE, source) }
      showNow(manager, tag)
    }
  }

  final override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    displayedPackage = null
    view.isInvisible = true
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        viewModel.packageInfoStateFlow.collectLatest { packageInfo ->
          if (canActOnDisplayedPackage) return@collectLatest
          displayedPackage = null
          view.isInvisible = true
          if (source == null || source != viewModel.requestedPackageSource) {
            dismissAllowingStateLoss()
          } else if (packageInfo != null) {
            if (bindPackage(packageInfo)) {
              displayedPackage = packageInfo
              view.isInvisible = false
            } else {
              dismissAllowingStateLoss()
            }
          }
        }
      }
    }
  }

  protected abstract suspend fun bindPackage(packageInfo: PackageInfo): Boolean

  private companion object {
    const val ARG_SOURCE = "detail_package_source"
  }
}
