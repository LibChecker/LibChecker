package com.absinthe.libchecker

import android.app.Application
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageParser
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.window.embedding.RuleController
import androidx.window.embedding.SplitController
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.key.Keyer
import coil3.network.cachecontrol.CacheControlCacheStrategy
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import coil3.svg.SvgDecoder
import com.absinthe.libchecker.app.MainLooperFilter
import com.absinthe.libchecker.data.monitor.initializeMonitorBinder
import com.absinthe.libchecker.data.monitor.observeMonitorRules
import com.absinthe.libchecker.data.settings.GlobalDeveloperSettingsRepository
import com.absinthe.libchecker.data.settings.PrivacyPreferences
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.di.appDetailModule
import com.absinthe.libchecker.di.appListModule
import com.absinthe.libchecker.di.appModule
import com.absinthe.libchecker.di.rulesModule
import com.absinthe.libchecker.di.settingsModule
import com.absinthe.libchecker.di.snapshotBackupModule
import com.absinthe.libchecker.di.snapshotComparisonModule
import com.absinthe.libchecker.di.snapshotCoreModule
import com.absinthe.libchecker.di.snapshotDisplayModule
import com.absinthe.libchecker.di.snapshotListModule
import com.absinthe.libchecker.di.snapshotTimeNodeModule
import com.absinthe.libchecker.di.snapshotTrackModule
import com.absinthe.libchecker.di.statisticsChartModule
import com.absinthe.libchecker.di.statisticsReferenceModule
import com.absinthe.libchecker.domain.app.detail.action.PackageShareCache
import com.absinthe.libchecker.domain.settings.appearance.NightModeResolver
import com.absinthe.libchecker.domain.settings.repository.AppearanceSettingsRepository
import com.absinthe.libchecker.ui.base.PackageIconFetcherFactory
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.Telemetry
import com.absinthe.libchecker.utils.UiUtils
import com.absinthe.libchecker.utils.apk.PackageIconKey
import com.absinthe.libchecker.utils.timber.FileLoggingTree
import com.absinthe.libchecker.utils.timber.ReleaseTree
import com.absinthe.libchecker.utils.timber.ThreadAwareDebugTree
import com.absinthe.libraries.utils.utils.Utility
import com.google.android.material.color.DynamicColors
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.ShizukuProvider
import timber.log.Timber

class LibCheckerApp : Application() {

  private val monitorProcess = OsUtils.atLeastQ() && getProcessName() == BuildConfig.APPLICATION_ID + ":monitor"
  private val appScope by lazy { MainScope() }

  override fun onCreate() {
    super.onCreate()

    app = this
    if (monitorProcess) {
      if (OsUtils.atLeastR() && !OsUtils.atLeastU()) {
        HiddenApiBypass.addHiddenApiExemptions("Landroid/view/SurfaceControlViewHost\$SurfacePackage;->getSurfaceControl(")
      }
      initializeMonitorBinder()
      return
    }
    bypass()

    if (BuildConfig.DEBUG) {
      Timber.plant(ThreadAwareDebugTree())
    } else {
      val developerSettings = GlobalDeveloperSettingsRepository()
      Timber.plant(ReleaseTree { developerSettings.debugMode })
    }
    val fileLogs = FileLoggingTree(appScope) { File(cacheDir, "logs") }
    Timber.plant(fileLogs)
    startKoin {
      androidLogger()
      androidContext(this@LibCheckerApp)
      modules(
        appModule(fileLogs),
        appDetailModule,
        appListModule,
        rulesModule,
        snapshotCoreModule,
        snapshotComparisonModule,
        snapshotBackupModule,
        snapshotDisplayModule,
        snapshotListModule,
        snapshotTimeNodeModule,
        snapshotTrackModule,
        statisticsChartModule,
        statisticsReferenceModule,
        settingsModule
      )
    }
    Telemetry.setEnable(PrivacyPreferences().anonymousAnalyticsEnabled)
    appScope.launch(Dispatchers.IO) { RulesRepository.init(this@LibCheckerApp) }
    if (OsUtils.atLeastQ()) observeMonitorRules(appScope)
    Utility.init(this)
    val appearance = GlobalContext.get().get<AppearanceSettingsRepository>()
    if (OsUtils.atLeastT()) {
      AppCompatDelegate.setApplicationLocales(LocaleListCompat.create(appearance.currentLocale))
    }
    AppCompatDelegate.setDefaultNightMode(NightModeResolver.resolve(appearance.darkMode))
    DynamicColors.applyToActivitiesIfAvailable(this)
    initSplitController()

    SingletonImageLoader.setSafe {
      ImageLoader.Builder(this)
        .crossfade(true)
        .components {
          add(SvgDecoder.Factory())
          @OptIn(ExperimentalCoilApi::class)
          add(OkHttpNetworkFetcherFactory(cacheStrategy = { CacheControlCacheStrategy() }))
          add(Keyer<PackageInfo> { info, options -> PackageIconKey.create(info, options.context)?.value })
          add(PackageIconFetcherFactory())
        }
        .build()
    }
    appScope.launch(Dispatchers.IO) {
      clearCache()
    }
  }

  override fun attachBaseContext(base: Context?) {
    super.attachBaseContext(base)
    if (OsUtils.atLeastQ()) ShizukuProvider.enableMultiProcessSupport(!monitorProcess)
    if (!monitorProcess) MainLooperFilter.start()
  }

  private fun initSplitController() {
    val ratio = UiUtils.getScreenAspectRatio()
    val hasHinge = UiUtils.hasHinge()
    val splitSupportStatus = SplitController.getInstance(this).splitSupportStatus
    Timber.d("initSplitController: getScreenAspectRatio: $ratio, hasHinge=$hasHinge, splitSupportStatus=$splitSupportStatus")
    runCatching {
      if (splitSupportStatus == SplitController.SplitSupportStatus.SPLIT_AVAILABLE) {
        RuleController.getInstance(this).setRules(
          if (hasHinge || ratio in 0.85f..1.15f) {
            RuleController.parseRules(this, R.xml.main_split_config_foldable)
          } else {
            RuleController.parseRules(this, R.xml.main_split_config)
          }
        )
      }
    }
  }

  @Suppress("SoonBlockedPrivateApi, DiscouragedPrivateApi")
  private fun bypass() {
    if (OsUtils.atLeastP()) {
      HiddenApiBypass.addHiddenApiExemptions("")
    }

    runCatching {
      // bypass PackageParser check
      // see also: https://cs.android.com/android/platform/superproject/main/+/main:frameworks/base/core/java/android/content/pm/PackageParser.java;l=2695
      PackageParser::class.java.getDeclaredField("SDK_VERSION").apply {
        isAccessible = true
        set(null, Integer.MAX_VALUE)
      }
    }.onFailure {
      Timber.w("bypass [PackageParser check] failed")
    }
  }

  private fun clearCache() {
    PackageShareCache.prune(cacheDir)
    File(cacheDir, "shared_snapshot_reports").takeIf { it.isDirectory }?.deleteRecursively()
  }

  companion object {
    //noinspection StaticFieldLeak
    lateinit var app: Application
  }
}
