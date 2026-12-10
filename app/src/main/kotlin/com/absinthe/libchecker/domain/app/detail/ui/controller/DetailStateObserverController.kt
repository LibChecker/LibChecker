package com.absinthe.libchecker.domain.app.detail.ui.controller

import com.absinthe.libchecker.domain.app.detail.presentation.DetailScreenState
import com.absinthe.libchecker.domain.app.model.VersionedFeature
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

class DetailStateObserverController(
  private val viewModel: DetailScreenState,
  private val coroutineScope: CoroutineScope,
  private val onFiltersChanged: () -> Unit,
  private val onOnlineRuleAnalysisVisibilityChanged: (Boolean) -> Unit,
  private val onFeatureAdded: (VersionedFeature) -> Unit,
  private val onFeatureLoadingChanged: (Boolean) -> Unit,
  private val onAbiBundleChanged: (abi: Int, abiSet: Collection<Int>) -> Unit
) {

  fun observe() {
    combine(viewModel.filters.state, viewModel.filters.itemCounts, viewModel.tabs.state, viewModel.tabs.processes) { _, _, _, _ -> onFiltersChanged() }
      .launchIn(coroutineScope)
    viewModel.onlineStatisticRulesAvailable.onEach { visible ->
      onOnlineRuleAnalysisVisibilityChanged(visible)
    }.launchIn(coroutineScope)
  }

  private var featureBinding: Job? = null

  fun clearFeatures() {
    featureBinding?.cancel()
    featureBinding = null
  }

  fun bindFeatures() {
    clearFeatures()
    val state = viewModel.featureState
    val generation = viewModel.tabs.session
    featureBinding = coroutineScope.launch {
      var rendered = 0
      state.featuresFlow.onEach { features ->
        if (generation == viewModel.tabs.session) {
          while (rendered < features.size) onFeatureAdded(features[rendered++])
        }
      }.launchIn(this)
      state.isLoading.onEach { loading ->
        if (generation == viewModel.tabs.session) onFeatureLoadingChanged(loading)
      }.launchIn(this)
      state.abiBundleStateFlow.onEach { bundle ->
        if (generation == viewModel.tabs.session && bundle != null) onAbiBundleChanged(bundle.abi, bundle.abiSet)
      }.launchIn(this)
    }
  }
}
