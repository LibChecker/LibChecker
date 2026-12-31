package com.absinthe.libchecker.di

import com.absinthe.libchecker.domain.snapshot.comparison.archive.BuildArchiveSnapshotItemUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.presentation.SnapshotComparisonReader
import com.absinthe.libchecker.domain.snapshot.comparison.presentation.SnapshotComparisonViewModel
import com.absinthe.libchecker.domain.snapshot.comparison.presentation.SnapshotComparisonWorkflow
import com.absinthe.libchecker.domain.snapshot.comparison.presentation.SnapshotTimestampFormatter
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.BuildPackageComparisonSnapshotItemUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotDiffsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemWithInstalledAppUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotListsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotWithInstalledAppsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.snapshotResourceConfiguration
import com.absinthe.libchecker.domain.snapshot.display.FormatSnapshotTimestampUseCase
import com.absinthe.libchecker.utils.extensions.requireAvailableCacheDir
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.module

val snapshotComparisonModule = module {
  factory { BuildArchiveSnapshotItemUseCase(androidContext(), get()) }
  factory {
    val reader = get<BuildArchiveSnapshotItemUseCase>()
    val context = androidContext()
    SnapshotComparisonWorkflow(get()) { inputs, size ->
      reader.prepareArchives(inputs, size, context::requireAvailableCacheDir)
    }
  }
  factory { BuildPackageComparisonSnapshotItemUseCase(androidContext().packageManager) }
  factory { CompareSnapshotItemsUseCase() }
  factory { CompareSnapshotListsUseCase(get()) }
  factory {
    val context = androidContext()
    CompareSnapshotWithInstalledAppsUseCase(context.packageManager, get(), get(), get(), get()) {
      snapshotResourceConfiguration(context.resources.configuration)
    }
  }
  single { CompareSnapshotDiffsUseCase(get(), get(), get()) }
  factory { CompareSnapshotItemWithInstalledAppUseCase(androidContext().packageManager, get(), get(), get(), get()) }

  factory<SnapshotComparisonReader> { get<CompareSnapshotDiffsUseCase>() }
  factory<SnapshotTimestampFormatter> { get<FormatSnapshotTimestampUseCase>() }
  viewModelOf(::SnapshotComparisonViewModel)
}
