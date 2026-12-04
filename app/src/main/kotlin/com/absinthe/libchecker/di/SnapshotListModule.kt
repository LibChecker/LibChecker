package com.absinthe.libchecker.di

import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.detail.usecase.BuildSnapshotTitleDisplayDataUseCase
import com.absinthe.libchecker.domain.snapshot.detail.usecase.SnapshotDetailSectionBuilder
import com.absinthe.libchecker.domain.snapshot.display.FormatSnapshotTimestampUseCase
import com.absinthe.libchecker.domain.snapshot.list.capture.CaptureInstalledSnapshotUseCase
import com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotListWorkflow
import com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotViewModel
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotCapturePlanUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotItemDisplayDataUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotListUpdatePlanUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotSystemPropDisplayDataUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotTimeNodeListDataUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.DeleteSnapshotTimeStampUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.GetSnapshotPackageIconSourcesUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.RefreshSnapshotRepresentativeAppsUseCase
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val snapshotListModule = module {
  factory {
    CaptureInstalledSnapshotUseCase(
      androidContext().packageManager,
      get(),
      get(),
      get(),
      get(),
      get(),
      get()
    )
  }
  factory { SnapshotDetailSectionBuilder(androidContext(), get()) }
  factory { BuildSnapshotTitleDisplayDataUseCase(androidContext()) }
  factory { BuildSnapshotCapturePlanUseCase(get()) }
  factory { BuildSnapshotItemDisplayDataUseCase(androidContext()) }
  factory { BuildSnapshotListUpdatePlanUseCase(get(), get(), get()) }
  factory { GetSnapshotPackageIconSourcesUseCase(get()) }
  factory { BuildSnapshotSystemPropDisplayDataUseCase(get()) }
  factory {
    val snapshotRepository = get<SnapshotRepository>()
    BuildSnapshotTimeNodeListDataUseCase(
      getSnapshotPackageIconSources = get(),
      getSnapshotCountsByTimestamp = snapshotRepository::getSnapshotCountsByTimestamp,
      refreshRepresentativeApps = get<RefreshSnapshotRepresentativeAppsUseCase>()::invoke,
      formatTimestamp = get<FormatSnapshotTimestampUseCase>()::invoke
    )
  }
  factory { DeleteSnapshotTimeStampUseCase(get(), get()) }
  factory {
    SnapshotListWorkflow(
      repository = get(),
      appListRepository = get(),
      compareSnapshotDiffs = get(),
      compareSnapshotItemWithInstalledApp = get(),
      compareSnapshotItems = get(),
      snapshotDashboardCounter = get(),
      snapshotDetailSectionBuilder = get(),
      snapshotRepository = get(),
      buildSnapshotCapturePlanUseCase = get(),
      getSnapshotPackageIconSourcesUseCase = get(),
      buildSnapshotListUpdatePlanUseCase = get(),
      buildSnapshotSystemPropDisplayDataUseCase = get(),
      buildSnapshotTimeNodeListDataUseCase = get(),
      deleteSnapshotTimeStampUseCase = get(),
      formatSnapshotTimestampUseCase = get(),
      snapshotSelection = get(),
      snapshotSettingsRepository = get(),
      updateSnapshotAutoRemoveThresholdUseCase = get(),
      snapshotTrackChangeRepository = get(),
      computeSnapshotContributionsUseCase = get()
    )
  }

  viewModel {
    SnapshotViewModel(
      savedState = get(),
      snapshotListWorkflow = get()
    )
  }
}
