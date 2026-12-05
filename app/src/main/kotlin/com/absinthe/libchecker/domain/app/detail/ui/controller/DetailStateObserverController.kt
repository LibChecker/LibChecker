package com.absinthe.libchecker.domain.app.detail.ui.controller

import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.model.VersionedFeature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

class DetailStateObserverController(
  private val viewModel: DetailViewModel,
  private val coroutineScope: CoroutineScope,
  private val onFiltersChanged: () -> Unit,
  private val onOnlineRuleAnalysisVisibilityChanged: (Boolean) -> Unit,
  private val onFeatureAdded: (VersionedFeature) -> Unit,
  private val onFeatureLoadingChanged: (Boolean) -> Unit,
  private val onAbiBundleChanged: (abi: Int, abiSet: Collection<Int>) -> Unit
) {

  fun observe() {
    combine(viewModel.filters.state, viewModel.filters.itemCounts, viewModel.tabs.state, viewModel.contentState.processesMap) { _, _, _, _ -> onFiltersChanged() }
      .launchIn(coroutineScope)
    viewModel.onlineStatisticRulesAvailable.onEach { visible ->
      onOnlineRuleAnalysisVisibilityChanged(visible)
    }.launchIn(coroutineScope)
    viewModel.featureState.featuresFlow.onEach { feature ->
      onFeatureAdded(feature)
    }.launchIn(coroutineScope)
    viewModel.featureState.isLoading.onEach { loading ->
      onFeatureLoadingChanged(loading)
    }.launchIn(coroutineScope)
    viewModel.featureState.abiBundleStateFlow.onEach { bundle ->
      if (bundle != null) {
        onAbiBundleChanged(bundle.abi, bundle.abiSet)
      }
    }.launchIn(coroutineScope)
  }
}
