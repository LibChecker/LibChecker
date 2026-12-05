package com.absinthe.libchecker.domain.app.detail.ui.controller

import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.domain.app.detail.model.ProcessBarRenderState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.DetailProcessBarController

class DetailListInteractionController(
  private val viewModel: DetailViewModel,
  private val processBarController: DetailProcessBarController,
  private val notGrantedLabel: String,
  private val notGrantedColor: Int,
  private val onProcessActionVisible: (Boolean) -> Unit,
  private val onCurrentItemsCountChanged: (Int) -> Unit
) {
  private var displayedCount: Int? = null

  fun onSearchTextChanged(newText: String) = viewModel.filters.search(newText)

  fun onProcessFilterChanged(process: String?) = viewModel.filters.select(viewModel.tabs.state.value.selectedType ?: NATIVE, process)

  fun toggleProcessMode() = viewModel.filters.toggleProcessMode()

  fun toggleSortMode() = viewModel.filters.toggleSortMode()

  fun render() {
    val type = viewModel.tabs.state.value.selectedType ?: NATIVE
    val count = viewModel.filters.itemCounts.value[type] ?: 0
    if (displayedCount != count) {
      displayedCount = count
      onCurrentItemsCountChanged(count)
    }
    val filter = viewModel.filters.state.value.forTab(type)
    val data = viewModel.buildProcessFilterData(type, notGrantedLabel, notGrantedColor)
    onProcessActionVisible(data.processToolIconVisible)
    processBarController.render(
      ProcessBarRenderState.create(
        processColors = data.processMap,
        selectedProcess = if (filter.onlyNotGranted) notGrantedLabel else filter.process,
        processMode = filter.processMode,
        hasNonGrantedPermissions = type == PERMISSION && data.processMap.isNotEmpty()
      )
    )
  }
}
