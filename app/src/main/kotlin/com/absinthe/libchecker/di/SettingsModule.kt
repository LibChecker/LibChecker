package com.absinthe.libchecker.di

import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.data.about.AndroidAboutLibrariesRepository
import com.absinthe.libchecker.data.about.AndroidGitHubContributorsRepository
import com.absinthe.libchecker.data.app.update.AndroidAppUpdateRepository
import com.absinthe.libchecker.data.settings.AndroidSettingsPlatform
import com.absinthe.libchecker.data.settings.EncryptedGitHubCredentialsRepository
import com.absinthe.libchecker.data.settings.GlobalAppearanceSettingsRepository
import com.absinthe.libchecker.data.settings.GlobalDeveloperSettingsRepository
import com.absinthe.libchecker.domain.about.repository.AboutLibrariesRepository
import com.absinthe.libchecker.domain.about.repository.GitHubContributorsRepository
import com.absinthe.libchecker.domain.app.detail.ui.ApkDetailActivity
import com.absinthe.libchecker.domain.app.update.AppUpdateRepository
import com.absinthe.libchecker.domain.app.update.BuildInAppUpdateDiffDataUseCase
import com.absinthe.libchecker.domain.settings.presentation.ExportAppsViewModel
import com.absinthe.libchecker.domain.settings.presentation.SettingsViewModel
import com.absinthe.libchecker.domain.settings.presentation.SettingsWorkflow
import com.absinthe.libchecker.domain.settings.repository.AppearanceSettingsRepository
import com.absinthe.libchecker.domain.settings.repository.DeveloperSettingsRepository
import com.absinthe.libchecker.domain.settings.repository.GitHubCredentialsRepository
import com.absinthe.libchecker.domain.settings.repository.MonitorIntroPreferences
import com.absinthe.libchecker.domain.settings.repository.SettingsPlatform
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.core.module.dsl.viewModelOf
import org.koin.dsl.module

val settingsModule = module {
  single { MonitorIntroPreferences() }
  single<GitHubCredentialsRepository> { EncryptedGitHubCredentialsRepository() }
  single<AboutLibrariesRepository> { AndroidAboutLibrariesRepository(androidContext()) }
  single<GitHubContributorsRepository> { AndroidGitHubContributorsRepository(get(), get()) }
  single<AppearanceSettingsRepository> { GlobalAppearanceSettingsRepository() }
  single<DeveloperSettingsRepository> { GlobalDeveloperSettingsRepository() }
  single<AppUpdateRepository> { AndroidAppUpdateRepository(androidContext(), get(), request = get(), race = get()) }

  factory { BuildInAppUpdateDiffDataUseCase(BuildConfig.APPLICATION_ID, androidContext().packageManager, get()) }
  single<SettingsPlatform> { AndroidSettingsPlatform(androidContext(), ApkDetailActivity::class.java.name, get()) }
  factory {
    SettingsWorkflow(
      isDevVersion = BuildConfig.IS_DEV_VERSION,
      isFoss = BuildConfig.IS_FOSS,
      versionCode = BuildConfig.VERSION_CODE,
      appUpdateRepository = get(),
      appearanceSettingsRepository = get(),
      cloudRulesRepository = get(),
      ruleSettingsRepository = get(),
      snapshotSettingsRepository = get(),
      libReferenceSettingsRepository = get()
    )
  }

  viewModel { ExportAppsViewModel(get()) { it.localizedMessage } }

  viewModelOf(::SettingsViewModel)
}
