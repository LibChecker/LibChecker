package com.absinthe.libchecker.domain.app.detail.ui.dialog

import android.os.Bundle
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.app.detail.model.ComponentDemo
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.view.ComponentMenuView
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import com.absinthe.libchecker.ui.navigation.showSdkDetail
import com.absinthe.libchecker.utils.Telemetry
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.activityViewModel

class ComponentMenuDialogFragment : BaseBottomSheetViewDialogFragment<ComponentMenuView>() {
  private val viewModel: DetailViewModel by activityViewModel()

  override fun initRootView() = ComponentMenuView(requireContext(), ::setExternalHeightAnimationRunning) {
    childFragmentManager.showSdkDetail(it, enableLibraryInsight = false)
  }

  override fun init() {
    maxPeekHeightPercentage = 0.8f
  }

  private var demo = ComponentDemo.Empty

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        viewModel.componentDemo.collect {
          demo = it
          render()
        }
      }
    }
  }

  override fun onResume() {
    super.onResume()
    render()
  }

  private fun render() {
    val filters = viewModel.filters.state.value
    root.bind(
      state = viewModel.getComponentMenuState(demo),
      sortMode = filters.sortMode,
      processEnabled = filters.processMode,
      onSortChanged = {
        if (it != viewModel.filters.state.value.sortMode) {
          viewModel.filters.setSortMode(it)
          render()
        }
      },
      onProcessChanged = {
        viewModel.filters.setProcessMode(it)
        render()
      }
    ) { item, checked ->
      viewModel.setComponentDisplayOption(item.option, checked)
      Telemetry.recordEvent(
        Constants.Event.APP_LIST_ADVANCED_MENU_ITEM_CHANGED,
        mapOf(
          Telemetry.Param.CONTENT to getString(item.labelRes),
          Telemetry.Param.VALUE to checked
        )
      )
      render()
    }
  }
}
