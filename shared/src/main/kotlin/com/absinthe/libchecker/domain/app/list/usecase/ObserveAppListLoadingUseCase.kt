package com.absinthe.libchecker.domain.app.list.usecase

import com.absinthe.libchecker.domain.app.repository.FeatureInitializationRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

class ObserveAppListLoadingUseCase(
  private val featureInitializationRepository: FeatureInitializationRepository
) {

  operator fun invoke(
    requestChangeRunning: Flow<Boolean>
  ): Flow<Boolean> {
    return combine(
      requestChangeRunning,
      featureInitializationRepository.state
    ) { isRequestChangeRunning, featureInitializationState ->
      // Unreadable or retryable packages are pending data, not evidence of an active task.
      isRequestChangeRunning || featureInitializationState.running
    }.distinctUntilChanged()
  }
}
