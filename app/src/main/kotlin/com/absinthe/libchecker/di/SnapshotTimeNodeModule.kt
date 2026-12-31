package com.absinthe.libchecker.di

import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotContributionUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.presentation.TimeNodeViewModel
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.UpdateSnapshotAutoRemoveThresholdUseCase
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.module

val snapshotTimeNodeModule = module {
  factory { UpdateSnapshotAutoRemoveThresholdUseCase(get(), get(), get()) }
  factory { CompareSnapshotContributionUseCase(get(), get(), get()) }
  viewModelOf(::TimeNodeViewModel)
}
