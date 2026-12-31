package com.absinthe.libchecker.di

import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.api.ApiUrls
import com.absinthe.libchecker.data.statistics.AndroidKotlinVersionRepository
import com.absinthe.libchecker.data.statistics.AndroidPackageChartSource
import com.absinthe.libchecker.data.statistics.AndroidPageSizeChartSource
import com.absinthe.libchecker.data.statistics.AndroidStatisticEvidenceRepository
import com.absinthe.libchecker.data.statistics.AssetStatisticCatalogDataSource
import com.absinthe.libchecker.data.statistics.BuiltInStatisticCatalogDataSource
import com.absinthe.libchecker.data.statistics.CachedAndroidDistributionRepository
import com.absinthe.libchecker.data.statistics.DefaultStatisticCatalogRepository
import com.absinthe.libchecker.data.statistics.GlobalChartSettingsRepository
import com.absinthe.libchecker.data.statistics.HttpOfficialStatisticRemoteSource
import com.absinthe.libchecker.data.statistics.OfficialStatisticBundleStore
import com.absinthe.libchecker.data.statistics.OfficialStatisticCatalogDataSource
import com.absinthe.libchecker.data.statistics.OfficialStatisticRemoteSource
import com.absinthe.libchecker.data.statistics.RemoteStatisticCatalogDataSource
import com.absinthe.libchecker.data.statistics.SharedPreferencesStatisticSelectionStore
import com.absinthe.libchecker.data.statistics.StatisticSelectionStore
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.statistics.chart.presentation.AndroidVersionLabels
import com.absinthe.libchecker.domain.statistics.chart.presentation.ChartPresenter
import com.absinthe.libchecker.domain.statistics.chart.presentation.ChartViewModel
import com.absinthe.libchecker.domain.statistics.chart.repository.AndroidDistributionRepository
import com.absinthe.libchecker.domain.statistics.chart.repository.ChartSettingsRepository
import com.absinthe.libchecker.domain.statistics.chart.repository.KotlinVersionRepository
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticCatalogRepository
import com.absinthe.libchecker.domain.statistics.chart.repository.StatisticEvidenceRepository
import com.absinthe.libchecker.domain.statistics.chart.usecase.BuildAndroidVersionLabelDisplayDataUseCase
import com.absinthe.libchecker.domain.statistics.chart.usecase.BuildDetailedKotlinChartDataUseCase
import com.absinthe.libchecker.domain.statistics.chart.usecase.GetAndroidDistributionUseCase
import com.absinthe.libchecker.domain.statistics.chart.usecase.ObserveChartFeatureInitializationPlansUseCase
import com.absinthe.libchecker.domain.statistics.chart.usecase.PackageChartSource
import com.absinthe.libchecker.domain.statistics.chart.usecase.PageSizeChartSource
import com.absinthe.libchecker.domain.statistics.chart.usecase.ResolveStatisticIconFileUseCase
import com.absinthe.libchecker.domain.statistics.chart.usecase.StatisticAppScanner
import com.absinthe.libchecker.domain.statistics.chart.usecase.ValidateStatisticCatalogUseCase
import com.absinthe.libchecker.domain.statistics.chart.usecase.ValidateStatisticSvgUseCase
import com.absinthe.libchecker.utils.SPUtils
import java.io.File
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.module

val statisticsChartModule = module {
  single<AndroidDistributionRepository> { CachedAndroidDistributionRepository(androidContext(), get()) }
  single<ChartSettingsRepository> { GlobalChartSettingsRepository() }
  single<BuiltInStatisticCatalogDataSource> {
    AssetStatisticCatalogDataSource(androidContext(), get())
  }
  single<OfficialStatisticRemoteSource> {
    val settings = get<RuleSettingsRepository>()
    val store = get<OfficialStatisticBundleStore>()
    HttpOfficialStatisticRemoteSource(get(), get(), { store.currentVersion }) { ApiUrls.rulesSources(settings.remoteRepository) }
  }
  single {
    OfficialStatisticBundleStore(
      rootDirectory = File(androidContext().filesDir, "statistics/official/v1"),
      validateCatalog = get(),
      validateSvg = get()
    )
  }
  single<RemoteStatisticCatalogDataSource> {
    OfficialStatisticCatalogDataSource(
      remoteSource = get(),
      bundleStore = get(),
      appVersionCode = BuildConfig.VERSION_CODE.toLong()
    )
  }
  single<StatisticSelectionStore> { SharedPreferencesStatisticSelectionStore(SPUtils.sp) }
  single<StatisticEvidenceRepository> {
    AndroidStatisticEvidenceRepository(androidContext().packageManager, get())
  }
  single<StatisticCatalogRepository> {
    DefaultStatisticCatalogRepository(
      builtIn = get(),
      official = get(),
      selectionStore = get()
    )
  }

  factory<AndroidVersionLabels> { BuildAndroidVersionLabelDisplayDataUseCase() }
  factory<PackageChartSource> { AndroidPackageChartSource(get()) }
  factory { StatisticAppScanner(get<StatisticEvidenceRepository>()) }
  single<KotlinVersionRepository> { AndroidKotlinVersionRepository(get()) }
  factory { BuildDetailedKotlinChartDataUseCase(get()) }
  factory<PageSizeChartSource> { AndroidPageSizeChartSource(get()) }
  factory { GetAndroidDistributionUseCase(get()) }
  factory { ObserveChartFeatureInitializationPlansUseCase(get()) }
  factory { ResolveStatisticIconFileUseCase() }
  factory { ValidateStatisticCatalogUseCase() }
  factory { ValidateStatisticSvgUseCase() }
  factory { ChartPresenter(get(), get(), get(), get(), get()) }

  viewModelOf(::ChartViewModel)
}
