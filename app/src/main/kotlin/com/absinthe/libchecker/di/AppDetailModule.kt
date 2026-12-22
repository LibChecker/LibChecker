package com.absinthe.libchecker.di

import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.api.ApiManager
import com.absinthe.libchecker.api.request.rulesDocumentRequest
import com.absinthe.libchecker.data.app.GlobalAppDetailSettingsRepository
import com.absinthe.libchecker.data.app.RemoteLibraryDetailRepository
import com.absinthe.libchecker.data.app.insight.RemoteLibraryInsightRepository
import com.absinthe.libchecker.domain.app.detail.action.AllowFileUriExposureUseCase
import com.absinthe.libchecker.domain.app.detail.action.DetailAppInfoResolver
import com.absinthe.libchecker.domain.app.detail.action.DetailItemResolver
import com.absinthe.libchecker.domain.app.detail.action.ExportAppPackageShareFileUseCase
import com.absinthe.libchecker.domain.app.detail.action.ExtractNativeLibraryUseCase
import com.absinthe.libchecker.domain.app.detail.action.PrepareAppPackageShareActionUseCase
import com.absinthe.libchecker.domain.app.detail.action.PrepareAppPackageShareFileUseCase
import com.absinthe.libchecker.domain.app.detail.content.DetailContentResolver
import com.absinthe.libchecker.domain.app.detail.feature.BuildAppDetailFeatureItemUseCase
import com.absinthe.libchecker.domain.app.detail.feature.GetAppDetailFeaturesUseCase
import com.absinthe.libchecker.domain.app.detail.header.GetHarmonyBundleInfoUseCase
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightDefinitionValidator
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightProbeEngine
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightRepository
import com.absinthe.libchecker.domain.app.detail.insight.ResolveLibraryInsightUseCase
import com.absinthe.libchecker.domain.app.detail.packageinfo.GetAppDetailPackageSizeUseCase
import com.absinthe.libchecker.domain.app.detail.packageinfo.GetAppDetailPackageUseCase
import com.absinthe.libchecker.domain.app.detail.presentation.DetailActionLoader
import com.absinthe.libchecker.domain.app.detail.presentation.DetailFilterController
import com.absinthe.libchecker.domain.app.detail.presentation.DetailPackageLoader
import com.absinthe.libchecker.domain.app.detail.presentation.DetailPresentationLoader
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.presentation.LibraryDetailViewModel
import com.absinthe.libchecker.domain.app.detail.presentation.LibraryInsightViewModel
import com.absinthe.libchecker.domain.app.detail.presentation.content.DetailContentLoader
import com.absinthe.libchecker.domain.app.detail.resource.ResolveAppResourceValueUseCase
import com.absinthe.libchecker.domain.app.detail.statistics.AnalyzeAppStatisticRulesUseCase
import com.absinthe.libchecker.domain.app.packageinfo.GetArchivePackageInfoUseCase
import com.absinthe.libchecker.domain.app.packageinfo.GetInstalledAppComparisonPackageUseCase
import com.absinthe.libchecker.domain.app.packageinfo.PrepareApkAnalysisPackageUseCase
import com.absinthe.libchecker.domain.app.repository.AppDetailSettingsRepository
import com.absinthe.libchecker.domain.app.repository.LibraryDetailRepository
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import java.io.File
import okhttp3.Cache
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

val appDetailModule = module {
  single<AppDetailSettingsRepository> { GlobalAppDetailSettingsRepository() }
  single<LibraryDetailRepository> { RemoteLibraryDetailRepository(get(), get()) }
  single<LibraryInsightRepository> {
    val client = ApiManager.okHttpClient.newBuilder()
      .cache(Cache(File(androidContext().cacheDir, "sdk-details-http"), 8L * 1024 * 1024))
      .build()
    val request = ApiManager.retrofit.rulesDocumentRequest(client)
    val settings = get<RuleSettingsRepository>()
    RemoteLibraryInsightRepository(request) { ApiManager.rulesRootsInPreferenceOrder(settings.remoteRepository) }
  }
  single { AllowFileUriExposureUseCase() }
  factory { DetailAppInfoResolver(androidContext(), get(), BuildConfig.APPLICATION_ID, get(), get(), get()) }
  factory { DetailItemResolver(androidContext().packageManager, get(), get(), get()) }
  factory { DetailContentResolver(androidContext(), get(), get(), get()) }
  factory { GetAppDetailFeaturesUseCase(get(), get()) }
  factory { GetHarmonyBundleInfoUseCase(androidContext()) }
  factory { LibraryInsightDefinitionValidator() }
  single { LibraryInsightProbeEngine() }
  factory { ResolveLibraryInsightUseCase(get(), get(), get()) }
  factory { GetAppDetailPackageUseCase(get()) }
  factory { GetAppDetailPackageSizeUseCase() }
  factory { ExtractNativeLibraryUseCase(androidContext(), BuildConfig.APPLICATION_ID) }
  factory { PrepareAppPackageShareFileUseCase(androidContext(), BuildConfig.APPLICATION_ID, get()) }
  factory { PrepareAppPackageShareActionUseCase(get()) }
  factory { ExportAppPackageShareFileUseCase(androidContext().contentResolver) }
  factory { ResolveAppResourceValueUseCase(androidContext().packageManager) }
  factory { BuildAppDetailFeatureItemUseCase() }
  factory { GetArchivePackageInfoUseCase() }
  factory { PrepareApkAnalysisPackageUseCase(androidContext().contentResolver, get()) }
  factory { GetInstalledAppComparisonPackageUseCase(get()) }
  factory { AnalyzeAppStatisticRulesUseCase(get(), get()) }
  factory {
    DetailActionLoader(
      context = androidContext(),
      sizes = get(),
      getAppDetailPackageSize = get(),
      appListSettingsRepository = get(),
      installedAppRepository = get(),
      appInfoResolver = get(),
      itemResolver = get(),
      extractNativeLibraryUseCase = get(),
      prepareAppPackageShareActionUseCase = get(),
      exportAppPackageShareFileUseCase = get()
    )
  }
  factory {
    DetailContentLoader(
      contentResolver = get(),
      appDetailSettingsRepository = get()
    )
  }
  factory {
    DetailFilterController(
      appDetailSettingsRepository = get()
    )
  }
  factory {
    DetailPresentationLoader(
      context = androidContext(),
      sizes = get(),
      installedAppRepository = get(),
      getAppDetailPackageSize = get(),
      getAppDetailFeaturesUseCase = get(),
      buildAppDetailFeatureItemUseCase = get()
    )
  }
  factory {
    DetailPackageLoader(
      getAppDetailPackage = get(),
      prepareApkAnalysisPackageUseCase = get(),
      getInstalledAppComparisonPackageUseCase = get(),
      buildPackageComparisonSnapshotItemUseCase = get()
    )
  }
  viewModel {
    DetailViewModel(
      detailActionLoader = get(),
      detailContentLoader = get(),
      filters = get(),
      detailPresentationLoader = get(),
      detailPackageLoader = get(),
      appListSettingsRepository = get(),
      analyzeAppStatisticRules = get(),
      ruleSettings = get(),
      ruleCatalog = get()
    )
  }
  viewModel { LibraryDetailViewModel(get(), get()) }
  viewModel { LibraryInsightViewModel(get(), get()) }
}
