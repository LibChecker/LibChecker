package com.absinthe.libchecker.di

import com.absinthe.libchecker.data.snapshot.AndroidSnapshotItemFactory
import com.absinthe.libchecker.data.snapshot.FileSnapshotDetailPayloadRepository
import com.absinthe.libchecker.data.snapshot.GlobalSnapshotSelectionRepository
import com.absinthe.libchecker.data.snapshot.GlobalSnapshotSettingsRepository
import com.absinthe.libchecker.data.snapshot.LocalSnapshotRepository
import com.absinthe.libchecker.data.snapshot.RoomSnapshotHistoryReader
import com.absinthe.libchecker.domain.snapshot.SnapshotComparisonSource
import com.absinthe.libchecker.domain.snapshot.SnapshotHistoryReader
import com.absinthe.libchecker.domain.snapshot.SnapshotItemFactory
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.domain.snapshot.detail.repository.SnapshotDetailPayloadRepository
import com.absinthe.libchecker.domain.snapshot.display.SnapshotDashboardCounter
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureBaseline
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelectionRepository
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.ComputeSnapshotContributionsUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.RefreshSnapshotRepresentativeAppsUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.SelectSnapshotRepresentativeAppsUseCase
import java.io.File
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.module

val snapshotCoreModule = module {
  single<SnapshotDetailPayloadRepository> {
    FileSnapshotDetailPayloadRepository(File(androidContext().cacheDir, "snapshot_details"))
  }
  single { SnapshotCaptureBaseline(File(androidContext().cacheDir, "local-snapshot-timestamp")) }
  single<SnapshotItemFactory> { AndroidSnapshotItemFactory() }
  single<SnapshotSelectionRepository> { GlobalSnapshotSelectionRepository() }
  single<SnapshotSettingsRepository> { GlobalSnapshotSettingsRepository() }
  single<SnapshotHistoryReader> { RoomSnapshotHistoryReader(get()) }
  single<SnapshotRepository> { LocalSnapshotRepository(get()) }
  factory<SnapshotComparisonSource> { get<SnapshotRepository>() }

  factory { SnapshotDashboardCounter(get(), get()) }
  single { SnapshotSelection(get()) }
  factory { SelectSnapshotRepresentativeAppsUseCase() }
  factory { RefreshSnapshotRepresentativeAppsUseCase(get(), get()) }
  factory { ComputeSnapshotContributionsUseCase(get(), getOrNull()) }
}
