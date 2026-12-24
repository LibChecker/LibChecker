package com.absinthe.libchecker.domain.statistics.reference.ui

import android.os.Bundle
import android.view.View
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.domain.statistics.reference.presentation.NativeLibraryCompanionsViewModel
import com.absinthe.libchecker.domain.statistics.reference.presentation.NativeLibraryCompanionsViewModel.State
import com.absinthe.libchecker.domain.statistics.reference.ui.view.NativeLibraryCompanionAppsBSDView
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.ui.navigation.launchDetailPage
import com.absinthe.libchecker.utils.extensions.putArguments
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.viewModel

class NativeLibraryCompanionAppsBSDFragment : BaseBottomSheetViewDialogFragment<NativeLibraryCompanionAppsBSDView>() {

  private val viewModel: NativeLibraryCompanionsViewModel by viewModel(ownerProducer = { requireParentFragment() })
  private val companionName get() = arguments?.getString(COMPANION_NAME).orEmpty()
  private val companionType get() = arguments?.getInt(COMPANION_TYPE) ?: SERVICE

  override fun initRootView() = NativeLibraryCompanionAppsBSDView(requireContext()) { item, hasComponent ->
    if (hasComponent) {
      activity?.launchDetailPage(item, companionName, companionType)
    } else {
      activity?.launchDetailPage(item, arguments?.getString(LIBRARY_NAME), NATIVE)
    }
  }

  override fun init() {
    maxPeekHeightPercentage = 0.8f
    root.setComponentName(companionName)
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    viewLifecycleOwner.lifecycleScope.launch {
      // The parent sheet scans again after process recreation.
      viewModel.uiState.first { it !is State.Loading }
      val companion = viewModel.companion(companionName, companionType)
      if (companion == null) {
        dismissAllowingStateLoss()
        return@launch
      }
      root.bind(viewModel.appGroups(companion))
    }
  }

  companion object {
    private const val LIBRARY_NAME = "libraryName"
    private const val COMPANION_NAME = "companionName"
    private const val COMPANION_TYPE = "companionType"

    fun newInstance(
      libraryName: String,
      companionName: String,
      @LibType companionType: Int
    ) = NativeLibraryCompanionAppsBSDFragment().putArguments(
      LIBRARY_NAME to libraryName,
      COMPANION_NAME to companionName,
      COMPANION_TYPE to companionType
    )
  }
}
