package com.absinthe.libchecker.di

import com.absinthe.libchecker.domain.snapshot.timenode.presentation.TimeNodeViewModel
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.UpdateSnapshotAutoRemoveThresholdUseCase
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val snapshotTimeNodeModule = module {
  factory { UpdateSnapshotAutoRemoveThresholdUseCase(get(), get(), get()) }
  viewModel {
    TimeNodeViewModel(
      savedState = get(),
      repository = get(),
      buildList = get(),
      contributions = get(),
      deleteNode = get(),
      retention = get(),
      compareInstalled = get(),
      compareItems = get(),
      iconSources = get(),
      formatTimestamp = get()
    )
  }
}
