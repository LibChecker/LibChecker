package com.absinthe.libchecker.domain.statistics.reference.ui

import android.os.Bundle
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.absinthe.libchecker.domain.statistics.reference.presentation.NativeLibraryCompanionsViewModel
import com.absinthe.libchecker.domain.statistics.reference.ui.view.NativeLibraryCompanionsBSDView
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.utils.extensions.putArguments
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel

class NativeLibraryCompanionsBSDFragment : BaseBottomSheetViewDialogFragment<NativeLibraryCompanionsBSDView>() {

  private val viewModel: NativeLibraryCompanionsViewModel by viewModel()

  override fun initRootView() = NativeLibraryCompanionsBSDView(requireContext()) { companion ->
    if (!childFragmentManager.isStateSaved && childFragmentManager.findFragmentByTag(APPS_TAG) == null) {
      NativeLibraryCompanionAppsBSDFragment.newInstance(
        libraryName = arguments?.getString(LIBRARY_NAME).orEmpty(),
        companionName = companion.name,
        companionType = companion.type
      ).showNow(childFragmentManager, APPS_TAG)
    }
  }

  override fun init() {
    maxPeekHeightPercentage = 0.8f
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    viewModel.open(arguments?.getStringArray(LIBRARY_PACKAGES).orEmpty().toSet())
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        viewModel.uiState.collect(root::bind)
      }
    }
  }

  companion object {
    private const val LIBRARY_NAME = "libraryName"
    private const val LIBRARY_PACKAGES = "libraryPackages"
    private const val APPS_TAG = "companionApps"

    fun newInstance(libraryName: String, libraryPackages: List<String>) = NativeLibraryCompanionsBSDFragment().putArguments(
      LIBRARY_NAME to libraryName,
      LIBRARY_PACKAGES to libraryPackages.toTypedArray()
    )
  }
}
