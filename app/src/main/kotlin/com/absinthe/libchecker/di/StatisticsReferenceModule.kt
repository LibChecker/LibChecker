package com.absinthe.libchecker.di

import com.absinthe.libchecker.data.statistics.AndroidPermissionLabelResolver
import com.absinthe.libchecker.data.statistics.GlobalLibReferenceSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceAppsViewModel
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceComputationController
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceViewModel
import com.absinthe.libchecker.domain.statistics.reference.presentation.NativeLibraryCompanionsViewModel
import com.absinthe.libchecker.domain.statistics.reference.presentation.ReferenceComputation
import com.absinthe.libchecker.domain.statistics.reference.repository.LibReferenceSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.repository.PermissionLabelResolver
import com.absinthe.libchecker.domain.statistics.reference.usecase.BuildLibReferenceDetailDialogRequestUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.ComputeLibReferenceUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetLibReferenceAppsUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetLibReferenceConfigUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetLibReferenceIconPackagesUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetNativeLibraryCompanionsUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.ObserveNativeReferenceAppsUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.ResolveNativeReferenceItemsUseCase
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.module

val statisticsReferenceModule = module {
  single<LibReferenceSettingsRepository> { GlobalLibReferenceSettingsRepository(get()) }
  single<PermissionLabelResolver> { AndroidPermissionLabelResolver(androidContext().packageManager) }

  factory { ComputeLibReferenceUseCase(get(), get()) }
  factory { GetLibReferenceConfigUseCase(get()) }
  factory { GetLibReferenceIconPackagesUseCase(get()) }
  factory { GetLibReferenceAppsUseCase(get(), get()) }
  factory { GetNativeLibraryCompanionsUseCase(get(), get(), get()) }
  factory { ObserveNativeReferenceAppsUseCase(get(), get(), get(), get()) }
  factory { ResolveNativeReferenceItemsUseCase(get(), get()) }
  factory { BuildLibReferenceDetailDialogRequestUseCase(get()) }
  factory<ReferenceComputation.Factory> { LibReferenceComputationController.Factory(get(), get(), get(), get()) }

  viewModelOf(::LibReferenceAppsViewModel)
  viewModelOf(::NativeLibraryCompanionsViewModel)
  viewModelOf(::LibReferenceViewModel)
}
