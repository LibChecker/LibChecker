package com.absinthe.libchecker.domain.statistics.reference.usecase

import com.absinthe.libchecker.constant.options.LibReferenceOptions
import com.absinthe.libchecker.domain.statistics.reference.repository.LibReferenceSettingsRepository

class GetLibReferenceConfigUseCase(
  private val settingsRepository: LibReferenceSettingsRepository
) {

  fun getReferenceConfig(): ComputeLibReferenceUseCase.ReferenceConfig {
    return ComputeLibReferenceUseCase.ReferenceConfig(
      showSystemApps = settingsRepository.showSystemApps,
      options = settingsRepository.options and LibReferenceOptions.ONLY_NOT_MARKED.inv()
    )
  }

  fun getMatchConfig(): ComputeLibReferenceUseCase.MatchConfig {
    return ComputeLibReferenceUseCase.MatchConfig(
      threshold = settingsRepository.threshold,
      onlyNotMarked = settingsRepository.options and LibReferenceOptions.ONLY_NOT_MARKED > 0
    )
  }
}
