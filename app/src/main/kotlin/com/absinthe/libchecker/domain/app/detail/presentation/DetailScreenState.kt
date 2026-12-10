package com.absinthe.libchecker.domain.app.detail.presentation

import kotlinx.coroutines.flow.StateFlow

interface DetailScreenState {
  val filters: DetailFilterController
  val tabs: DetailTabsStateHolder
  val featureState: DetailFeatureState
  val onlineStatisticRulesAvailable: StateFlow<Boolean>
}
