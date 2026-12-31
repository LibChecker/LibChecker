package com.absinthe.libchecker.di

import android.net.ConnectivityManager
import com.absinthe.libchecker.api.ApiManager
import com.absinthe.libchecker.api.GitHubApiInterceptor
import com.absinthe.libchecker.api.RetrofitRequests
import com.absinthe.libchecker.api.SourceRace
import com.absinthe.libchecker.api.request.AndroidDistributionRequest
import com.absinthe.libchecker.api.request.CloudRuleBundleRequest
import com.absinthe.libchecker.api.request.GetAppUpdateRequest
import com.absinthe.libchecker.api.request.GitHubRequest
import com.absinthe.libchecker.api.request.LibDetailRequest
import com.absinthe.libchecker.data.InstallMarkerStore
import com.absinthe.libchecker.data.app.font.BundledFontPreviewLoader
import com.absinthe.libchecker.data.home.LocalRecentVisitsRepository
import com.absinthe.libchecker.database.LCDao
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.domain.app.detail.model.BundledFontPreviewSession
import com.absinthe.libchecker.domain.app.maintenance.ClearApkCacheUseCase
import com.absinthe.libchecker.domain.app.model.FileSizeFormatter
import com.absinthe.libchecker.domain.home.presentation.HomeViewModel
import com.absinthe.libchecker.domain.home.presentation.RecentVisitsViewModel
import com.absinthe.libchecker.domain.home.recent.RecentVisitsRepository
import com.absinthe.libchecker.utils.SPUtils
import com.absinthe.libchecker.utils.timber.FileLoggingTree
import java.io.File
import okhttp3.Cache
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

fun appModule(fileLogs: FileLoggingTree) = module {
  single { fileLogs }
  single {
    val connectivity = androidContext().getSystemService(ConnectivityManager::class.java)
    SourceRace { connectivity?.activeNetwork?.networkHandle ?: 0L }
  }
  single {
    ApiManager.okHttpClient.newBuilder()
      .cache(Cache(File(androidContext().cacheDir, "public-metadata"), 8L * 1024 * 1024))
      .addInterceptor(GitHubApiInterceptor(get()))
      .build()
  }
  single { RetrofitRequests(get()) }
  single<AndroidDistributionRequest> { get<RetrofitRequests>() }
  single<CloudRuleBundleRequest> { get<RetrofitRequests>() }
  single<GetAppUpdateRequest> { get<RetrofitRequests>() }
  single<GitHubRequest> { get<RetrofitRequests>() }
  single<LibDetailRequest> { get<RetrofitRequests>() }

  single { FileSizeFormatter(androidContext(), get()) }
  factory<BundledFontPreviewSession> { BundledFontPreviewLoader(androidContext().cacheDir) }
  single { InstallMarkerStore(androidContext()) }
  single<LCDatabase> { LCDatabase.getDatabase() }
  single<LCDao> { get<LCDatabase>().lcDao() }
  single<RecentVisitsRepository> { LocalRecentVisitsRepository { SPUtils.sp } }
  viewModel {
    val clear = get<ClearApkCacheUseCase>()
    HomeViewModel({ clear() }, get())
  }
  viewModel { RecentVisitsViewModel(androidContext(), get(), get(), get(), get(), get(), get()) }
}
