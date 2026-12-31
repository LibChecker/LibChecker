package com.absinthe.libchecker.di

import android.os.Build
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.data.snapshot.FileSnapshotCaptureStage
import com.absinthe.libchecker.data.snapshot.LocalSnapshotBridgeAuthorization
import com.absinthe.libchecker.data.snapshot.findInstalledSnapshotPackage
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotBridgeAuthorization
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.detail.presentation.SnapshotDetailViewModel
import com.absinthe.libchecker.domain.snapshot.detail.usecase.BuildSnapshotTitleDisplayDataUseCase
import com.absinthe.libchecker.domain.snapshot.detail.usecase.CreateSnapshotReportShareUriUseCase
import com.absinthe.libchecker.domain.snapshot.detail.usecase.SnapshotDetailSectionBuilder
import com.absinthe.libchecker.domain.snapshot.display.BuildSnapshotItemDisplayDataUseCase
import com.absinthe.libchecker.domain.snapshot.display.FormatSnapshotTimestampUseCase
import com.absinthe.libchecker.domain.snapshot.list.capture.CaptureInstalledSnapshotUseCase
import com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotListViewModel
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotCapturePlanUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotListUpdatePlanUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotSystemPropDisplayDataUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotTimeNodeListDataUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.DeleteSnapshotTimeStampUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.GetSnapshotPackageIconSourcesUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.RefreshSnapshotRepresentativeAppsUseCase
import com.absinthe.libchecker.services.SnapshotCaptureCoordinator
import java.io.File
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val snapshotListModule = module {
  factory {
    val stage = File(androidContext().cacheDir, "snapshot-capture.stage")
    CaptureInstalledSnapshotUseCase(
      androidContext().packageManager,
      get(),
      get(),
      get(),
      ::findInstalledSnapshotPackage,
      get(),
      get(),
      get(),
      get()
    ) { FileSnapshotCaptureStage(stage) }
  }
  factory { SnapshotDetailSectionBuilder(androidContext(), get(), get(), get()) }
  factory { CreateSnapshotReportShareUriUseCase(androidContext()) }
  factory { BuildSnapshotTitleDisplayDataUseCase(androidContext(), get()) }
  single<SnapshotBridgeAuthorization> { LocalSnapshotBridgeAuthorization() }
  factory { BuildSnapshotCapturePlanUseCase(get(), get<SnapshotBridgeAuthorization>()::key) }
  factory { BuildSnapshotItemDisplayDataUseCase(androidContext(), get()) }
  factory { BuildSnapshotListUpdatePlanUseCase(get(), get(), get()) }
  factory { GetSnapshotPackageIconSourcesUseCase(get()) }
  factory {
    BuildSnapshotSystemPropDisplayDataUseCase(get()) {
      mapOf(
        Constants.SystemProps.RO_BUILD_ID to Build.ID,
        Constants.SystemProps.RO_BUILD_VERSION_SECURITY_PATCH to Build.VERSION.SECURITY_PATCH
      )
    }
  }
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
  viewModel { SnapshotDetailViewModel(get(), get(), get(), get(), get(), get()) }
  viewModel {
    SnapshotListViewModel(
      savedState = get(),
      repository = get(),
      compareSnapshotDiffs = get(),
      compareSnapshotItemWithInstalledApp = get(),
      snapshotDashboardCounter = get(),
      buildSnapshotCapturePlanUseCase = get(),
      buildSnapshotListUpdatePlanUseCase = get(),
      buildSnapshotSystemPropDisplayDataUseCase = get(),
      formatSnapshotTimestampUseCase = get(),
      snapshotSelection = get(),
      snapshotSettingsRepository = get(),
      snapshotTrackChangeRepository = get(),
      captureState = SnapshotCaptureCoordinator.process.state,
      packageChanges = get<InstalledAppRepository>().packageChanges
    )
  }
}
