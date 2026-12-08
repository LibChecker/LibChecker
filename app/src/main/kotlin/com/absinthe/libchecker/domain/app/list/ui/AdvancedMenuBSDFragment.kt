package com.absinthe.libchecker.domain.app.list.ui

import android.content.DialogInterface
import com.absinthe.libchecker.constant.options.withOption
import com.absinthe.libchecker.domain.app.list.model.AdvancedMenuAction
import com.absinthe.libchecker.domain.app.list.model.buildAdvancedMenuBottomSheetState
import com.absinthe.libchecker.domain.app.list.ui.view.AdvancedMenuBSDView
import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository
import com.absinthe.libchecker.ui.base.BaseBottomSheetViewDialogFragment
import org.koin.android.ext.android.inject

class AdvancedMenuBSDFragment : BaseBottomSheetViewDialogFragment<AdvancedMenuBSDView>() {

  private val settings: AppListSettingsRepository by inject()
  private var initialOptions = 0
  private var currentAdvancedOptions = 0

  override fun initRootView(): AdvancedMenuBSDView = AdvancedMenuBSDView(requireContext())

  override fun init() {
    maxPeekHeightPercentage = 0.8f
    initialOptions = settings.displayOptions
    currentAdvancedOptions = initialOptions
    render()
  }

  override fun onDismiss(dialog: DialogInterface) {
    if (currentAdvancedOptions != initialOptions) {
      settings.setDisplayOptions(currentAdvancedOptions)
      initialOptions = currentAdvancedOptions
    }
    super.onDismiss(dialog)
  }

  private fun render() {
    root.bind(
      state = buildAdvancedMenuBottomSheetState(
        displayOptions = currentAdvancedOptions
      ),
      onAction = ::handleAction
    )
  }

  private fun handleAction(action: AdvancedMenuAction) {
    currentAdvancedOptions = when (action) {
      is AdvancedMenuAction.SortChanged -> action.displayOptions

      is AdvancedMenuAction.DisplayOptionChanged ->
        currentAdvancedOptions.withOption(action.item.option, action.isChecked)
    }
    render()
  }
}
