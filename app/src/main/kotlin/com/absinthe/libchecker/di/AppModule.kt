package com.absinthe.libchecker.di

import com.absinthe.libchecker.api.ApiManager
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
import com.absinthe.libchecker.domain.app.model.FileSizeFormatter
import com.absinthe.libchecker.domain.home.presentation.HomeViewModel
import com.absinthe.libchecker.domain.home.presentation.RecentVisitsViewModel
import com.absinthe.libchecker.domain.home.recent.RecentVisitsRepository
import com.absinthe.libchecker.utils.SPUtils
import com.absinthe.libchecker.utils.timber.FileLoggingTree
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

fun appModule(fileLogs: FileLoggingTree) = module {
  single { fileLogs }
  single<AndroidDistributionRequest> { ApiManager.requests }
  single<CloudRuleBundleRequest> { ApiManager.requests }
  single<GetAppUpdateRequest> { ApiManager.requests }
  single<GitHubRequest> { ApiManager.requests }
  single<LibDetailRequest> { ApiManager.requests }

  single { FileSizeFormatter(androidContext(), get()) }
  factory<BundledFontPreviewSession> { BundledFontPreviewLoader(androidContext().cacheDir) }
  single { InstallMarkerStore(androidContext()) }
  single<LCDatabase> { LCDatabase.getDatabase() }
  single<LCDao> { get<LCDatabase>().lcDao() }
  single<RecentVisitsRepository> { LocalRecentVisitsRepository { SPUtils.sp } }
  viewModel { HomeViewModel(get(), get()) }
  viewModel { RecentVisitsViewModel(androidContext(), get(), get(), get(), get(), get(), get()) }
}
