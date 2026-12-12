package com.absinthe.libchecker.domain.app.detail.feature

import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.AdaptiveIconDrawable
import com.absinthe.libchecker.app.SystemServices
import com.absinthe.libchecker.compat.PackageManagerCompat
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinBuildMetadata
import com.absinthe.libchecker.domain.app.detail.model.AppIconItem
import com.absinthe.libchecker.domain.app.feature.readPackageFeatures
import com.absinthe.libchecker.domain.app.model.VersionedFeature
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.extensions.getVersionCode
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class GetAppDetailFeaturesUseCase(
  private val appListRepository: AppListRepository,
  private val installedAppRepository: InstalledAppRepository
) {

  suspend operator fun invoke(
    packageInfo: PackageInfo,
    cachedFeatures: Int? = null,
    isApk: Boolean,
    onFeature: suspend (VersionedFeature) -> Unit = {},
    onAppIcons: suspend (List<AppIconItem>) -> Unit = {}
  ): AppDetailFeatures {
    val features = mutableListOf<VersionedFeature>()
    suspend fun emitFeature(feature: VersionedFeature) {
      features.add(feature)
      onFeature(feature)
    }

    emitFeature(VersionedFeature(Features.Ext.APPLICATION_PROP))

    if (OsUtils.atLeastR() && !isApk) {
      val info = installedAppRepository.getInstallSource(packageInfo.packageName)
      if (info?.installingPackageName != null) {
        emitFeature(
          VersionedFeature(
            Features.Ext.APPLICATION_INSTALL_SOURCE,
            info.initiatingPackageName
          )
        )
      }
    }

    val featureContext = currentCoroutineContext()
    val source = if (isApk) AnalysisSource.Archive(packageInfo) else AnalysisSource.Installed(packageInfo)
    val evidence = readPackageFeatures(
      source,
      installedAppRepository,
      appListRepository,
      cachedFeatures = if (isApk) 0 else cachedFeatures ?: installedFeatures(packageInfo),
      includeR8 = true
    )
    val flags = evidence.flags
    if (flags and Features.SPLIT_APKS != 0) emitFeature(VersionedFeature(Features.SPLIT_APKS))
    if (flags and Features.XPOSED_MODULE != 0) emitFeature(VersionedFeature(Features.XPOSED_MODULE))
    if (flags and Features.KOTLIN_USED != 0) {
      emitFeature(VersionedFeature(Features.KOTLIN_USED, extras = evidence.kotlin.toKotlinDialogEntries()))
    }
    if (evidence.fonts.isNotEmpty()) {
      emitFeature(VersionedFeature(Features.Ext.BUNDLED_FONTS, bundledFonts = evidence.fonts))
    }
    if (flags and Features.AGP != 0 || evidence.agp != null || evidence.r8.isNotEmpty()) {
      emitFeature(
        VersionedFeature(
          Features.AGP,
          evidence.agp,
          extras = evidence.r8.takeIf { it.isNotEmpty() }?.let { mapOf("R8" to formatR8Versions(it)) }
        )
      )
    }
    if (flags and Features.JETPACK_COMPOSE != 0) emitFeature(VersionedFeature(Features.JETPACK_COMPOSE, evidence.compose))
    if (flags and Features.PLAY_SIGNING != 0) emitFeature(VersionedFeature(Features.PLAY_SIGNING))
    if (flags and Features.PWA != 0) emitFeature(VersionedFeature(Features.PWA))

    val appFunctions = evidence.appFunctions
    if (appFunctions.isNotEmpty()) {
      emitFeature(VersionedFeature(Features.Ext.APP_FUNCTION, appFunctions = appFunctions))
    }

    val appIcons = if (isApk) getArchiveAppIcons(packageInfo) { featureContext.ensureActive() } else getInstalledAppIcons(packageInfo)
    onAppIcons(appIcons)
    if (appIcons.isNotEmpty()) {
      emitFeature(VersionedFeature(Features.Ext.APPLICATION_ICONS))
    }

    if (evidence.isPageSizeCompat) {
      emitFeature(VersionedFeature(Features.Ext.ELF_PAGE_SIZE_16KB_COMPAT))
    }

    if (evidence.hasComposeResources) {
      emitFeature(VersionedFeature(Features.COMPOSE_MULTIPLATFORM_RESOURCES))
    }

    return AppDetailFeatures(features, appIcons)
  }

  // A task intent or reference return location can outlive the target installation.
  private suspend fun installedFeatures(info: PackageInfo): Int {
    val cached = appListRepository.getItem(info.packageName) ?: return 0
    if (cached.isArchived || cached.packageName != info.packageName ||
      cached.versionCode != info.getVersionCode() || cached.installedTime != info.firstInstallTime ||
      cached.lastUpdatedTime != info.lastUpdateTime
    ) {
      return 0
    }
    return cached.features
  }

  private fun getArchiveAppIcons(packageInfo: PackageInfo, checkCancelled: () -> Unit): List<AppIconItem> {
    val appInfo = packageInfo.applicationInfo ?: return emptyList()
    val alternateIcons = packageInfo.archiveLauncherIconIds(checkCancelled)
    if (alternateIcons.isEmpty() && (!OsUtils.atLeastT() || appInfo.icon == 0)) return emptyList()
    val resources = runCatching {
      SystemServices.packageManager.getResourcesForApplication(appInfo)
    }.getOrElse { failure ->
      if (failure !is PackageManager.NameNotFoundException) throw failure
      return emptyList()
    }
    return buildList {
      if (OsUtils.atLeastT() && appInfo.icon != 0) {
        val icon = runCatching { resources.getDrawable(appInfo.icon, null) }.getOrNull()
        if (icon is AdaptiveIconDrawable && icon.monochrome != null) add(AppIconItem(icon, true))
      }
      alternateIcons.forEach { iconId ->
        val icon = runCatching { resources.getDrawable(iconId, null) }.getOrNull()
        if (icon != null) add(AppIconItem(icon, false))
      }
    }
  }

  private fun getInstalledAppIcons(packageInfo: PackageInfo): List<AppIconItem> {
    val applicationInfo = packageInfo.applicationInfo ?: return emptyList()
    val packageManager = SystemServices.packageManager
    val icons = mutableListOf<AppIconItem>()

    val mainIcon = packageManager.getApplicationIcon(applicationInfo)

    var hasAddedMonochrome = false
    if (OsUtils.atLeastT() && mainIcon is AdaptiveIconDrawable && mainIcon.monochrome != null) {
      icons.add(AppIconItem(mainIcon, true))
      hasAddedMonochrome = true
    }

    if (!hasAddedMonochrome && OsUtils.atLeastT() && applicationInfo.icon != 0) {
      runCatching {
        val resources = packageManager.getResourcesForApplication(applicationInfo)
        val rawIcon = resources.getDrawable(applicationInfo.icon, null)

        if (rawIcon is AdaptiveIconDrawable && rawIcon.monochrome != null) {
          icons.add(AppIconItem(rawIcon, true))
        }
      }.getOrElse { failure ->
        if (failure !is Exception) throw failure
        Unit
      }
    }

    val altIconsIntent = Intent(Intent.ACTION_MAIN).apply {
      addCategory(Intent.CATEGORY_LAUNCHER)
      setPackage(packageInfo.packageName)
    }
    val intents = PackageManagerCompat.queryIntentActivities(altIconsIntent, PackageManager.MATCH_DISABLED_COMPONENTS)
    val iconResSet = mutableSetOf(applicationInfo.icon)
    intents
      .asSequence()
      .filter { !iconResSet.contains(it.iconResource) }
      .map {
        iconResSet.add(it.iconResource)
        it.loadIcon(SystemServices.packageManager)
      }
      .forEach { icons.add(AppIconItem(it, false)) }
    return icons
  }
}

data class AppDetailFeatures(
  val features: List<VersionedFeature>,
  val appIcons: List<AppIconItem>
)

internal fun KotlinBuildMetadata.toKotlinDialogEntries(): Map<String, String?> {
  return linkedMapOf<String, String?>("Kotlin" to kotlinVersion).apply {
    gradleVersion?.let { version -> put("Gradle", version) }
    javaVersion?.let { version -> put("Java", version) }
  }
}
