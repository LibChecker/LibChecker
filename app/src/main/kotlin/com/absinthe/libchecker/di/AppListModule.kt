package com.absinthe.libchecker.di

import android.os.Process
import androidx.core.net.toUri
import com.absinthe.libchecker.data.InstallMarkerStore
import com.absinthe.libchecker.data.app.AndroidAppListExportMetadata
import com.absinthe.libchecker.data.app.AndroidAppListItemFactory
import com.absinthe.libchecker.data.app.AndroidAppListPackages
import com.absinthe.libchecker.data.app.AppDataSource
import com.absinthe.libchecker.data.app.GlobalAppListSettingsRepository
import com.absinthe.libchecker.data.app.LocalAppDataSource
import com.absinthe.libchecker.data.app.LocalAppListRepository
import com.absinthe.libchecker.data.app.LocalInstalledAppRepository
import com.absinthe.libchecker.data.app.LocalPackageChangeObserver
import com.absinthe.libchecker.data.app.export.AndroidExportDocumentStore
import com.absinthe.libchecker.data.app.export.AndroidExportIconSource
import com.absinthe.libchecker.data.app.export.AndroidExportPackageSource
import com.absinthe.libchecker.domain.app.list.AppListItemFactory
import com.absinthe.libchecker.domain.app.list.GetAppLightColorUseCase
import com.absinthe.libchecker.domain.app.list.GetRandomAppIconUseCase
import com.absinthe.libchecker.domain.app.list.export.AppListExportMetadata
import com.absinthe.libchecker.domain.app.list.export.BuildAppExportNativeLibrariesUseCase
import com.absinthe.libchecker.domain.app.list.export.ExportAppListToUriUseCase
import com.absinthe.libchecker.domain.app.list.export.ExportAppListUseCase
import com.absinthe.libchecker.domain.app.list.export.ExportDocumentStore
import com.absinthe.libchecker.domain.app.list.export.ExportIconSource
import com.absinthe.libchecker.domain.app.list.export.ExportInstalledAppsToUriUseCase
import com.absinthe.libchecker.domain.app.list.export.ExportPackageSource
import com.absinthe.libchecker.domain.app.list.export.InstalledAppsExport
import com.absinthe.libchecker.domain.app.list.export.formatAppListTime
import com.absinthe.libchecker.domain.app.list.presentation.AppListViewModel
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListItemViewStatesUseCase
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListUpdatePlanUseCase
import com.absinthe.libchecker.domain.app.list.usecase.ExecuteAppIconPrefetchUseCase
import com.absinthe.libchecker.domain.app.list.usecase.FilterAppListItemsUseCase
import com.absinthe.libchecker.domain.app.list.usecase.GetAppListContentUseCase
import com.absinthe.libchecker.domain.app.list.usecase.InitializeAppListUseCase
import com.absinthe.libchecker.domain.app.list.usecase.InitializePendingAppFeaturesUseCase
import com.absinthe.libchecker.domain.app.list.usecase.ObserveAppListLoadingUseCase
import com.absinthe.libchecker.domain.app.maintenance.CheckRequiredPackageAvailabilityUseCase
import com.absinthe.libchecker.domain.app.maintenance.ClearApkCacheUseCase
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository
import com.absinthe.libchecker.domain.app.repository.AppListSource
import com.absinthe.libchecker.domain.app.repository.FeatureInitializationRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.app.search.HandleAppListSearchCommandUseCase
import com.absinthe.libchecker.domain.app.sync.AppListSyncCoordinator
import com.absinthe.libchecker.domain.app.sync.FeatureScanCoordinator
import com.absinthe.libchecker.domain.app.sync.SyncAppListChangesUseCase
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val appListModule = module {
  single<AppListSettingsRepository> { GlobalAppListSettingsRepository(get()) }
  single<AppDataSource> { LocalAppDataSource(hostPackage = androidContext().packageName) }
  single { LocalPackageChangeObserver(androidContext(), get()) }
  single<InstalledAppRepository> { LocalInstalledAppRepository(get(), get()) }
  single<AppListSource> { get<AppListRepository>() }
  single<AppListRepository> { LocalAppListRepository(get()) }
  single<AppListItemFactory> { AndroidAppListItemFactory(androidContext()) }
  single<AppListExportMetadata> { AndroidAppListExportMetadata(androidContext()) }
  single {
    val observer = get<LocalPackageChangeObserver>()
    val initialize = get<InitializePendingAppFeaturesUseCase>()
    FeatureScanCoordinator(observer::start, observer::stop, scan = { initialize() })
  }
  single<FeatureInitializationRepository> { get<FeatureScanCoordinator>() }

  factory { InitializeAppListUseCase(get(), get(), get()) }
  factory { ExecuteAppIconPrefetchUseCase() }
  factory { ObserveAppListLoadingUseCase(get()) }
  factory { SyncAppListChangesUseCase(get(), get(), get()) }
  factory { ExportAppListUseCase(get()) }
  factory { ExportAppListToUriUseCase(androidContext().contentResolver, get(), get()) }
  factory { FilterAppListItemsUseCase() }
  factory { GetAppListContentUseCase(androidContext().packageName, Process.is64Bit(), get(), get(), get()) }
  factory { HandleAppListSearchCommandUseCase(get(), ::formatAppListTime) }
  factory<ExportDocumentStore> { AndroidExportDocumentStore(androidContext().contentResolver) }
  factory<ExportIconSource> { AndroidExportIconSource(androidContext().packageManager) }
  factory<ExportPackageSource> { AndroidExportPackageSource() }
  factory { BuildAppExportNativeLibrariesUseCase() }
  factory<InstalledAppsExport> {
    ExportInstalledAppsToUriUseCase(androidContext(), get(), get(), get(), get(), get())
  }
  factory { BuildAppListItemViewStatesUseCase(AndroidAppListPackages(androidContext(), get())::snapshot) }
  factory { BuildAppListUpdatePlanUseCase() }
  factory { ClearApkCacheUseCase(androidContext()) }
  factory { CheckRequiredPackageAvailabilityUseCase(get()) }
  factory { GetAppLightColorUseCase(androidContext().packageManager) }
  factory { GetRandomAppIconUseCase(androidContext().packageManager, get()) }
  factory { InitializePendingAppFeaturesUseCase(get(), get()) }

  viewModel {
    val apps = get<AppListRepository>()
    val initialize = get<InitializeAppListUseCase>()
    val sync = get<SyncAppListChangesUseCase>()
    AppListSyncCoordinator(
      items = apps.items,
      changes = get<InstalledAppRepository>().packageChanges,
      displayChanges = get<AppDataSource>().displayChanges,
      hasItems = apps::hasItems,
      initialize = initialize::invoke,
      sync = sync::invoke,
      initialization = get<InstallMarkerStore>(),
      scans = get(),
      observeLoading = get()
    )
  }

  viewModel {
    val export = get<ExportAppListToUriUseCase>()
    AppListViewModel(
      savedState = get(),
      export = { destination, format -> export(destination.toUri(), format) },
      getAppListContentUseCase = get(),
      buildAppListItemViewStatesUseCase = get(),
      handleAppListSearchCommandUseCase = get(),
      appListSettingsRepository = get()
    )
  }
}
