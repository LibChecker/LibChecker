package com.absinthe.libchecker.domain.app.detail.feature

import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.drawable.AdaptiveIconDrawable
import com.absinthe.libchecker.app.SystemServices
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.PackageManagerCompat
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.database.entity.CURRENT_FEATURE_SCAN
import com.absinthe.libchecker.database.entity.FeatureUpdate
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.domain.app.buildmetadata.ComposeResourcesDetector.confirmComposeResources
import com.absinthe.libchecker.domain.app.buildmetadata.ComposeResourcesDetector.hasComposePayload
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinBuildMetadata
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeEvidenceReader
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeUsage
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinVersionInferenceHints
import com.absinthe.libchecker.domain.app.buildmetadata.PackageBuildVersions
import com.absinthe.libchecker.domain.app.buildmetadata.R8BuildMetadataDetector
import com.absinthe.libchecker.domain.app.buildmetadata.evidenceSplits
import com.absinthe.libchecker.domain.app.buildmetadata.readAgpVersion
import com.absinthe.libchecker.domain.app.buildmetadata.visitEvidenceSplits
import com.absinthe.libchecker.domain.app.detail.model.AppIconItem
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.collectFeatures
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.getNonArchiveFeatures
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.hasXposedModuleMetadata
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.isPWA
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.isPlayAppSigning
import com.absinthe.libchecker.domain.app.model.VersionedFeature
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.apk.AppFunctionReader
import com.absinthe.libchecker.utils.apk.font.BundledFontEntry
import com.absinthe.libchecker.utils.apk.font.BundledFontScanner
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.isPageSizeCompat
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.getVersionCode
import java.io.File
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
    val previous = if (isApk) 0 else (cachedFeatures ?: installedFeatures(packageInfo)).takeUnless { it == -1 } ?: 0
    val archive = runCatching {
      packageInfo.applicationInfo?.sourceDir?.let { ZipFileCompat(File(it)) }
    }.getOrElseRecoverable { e ->
      null
    }
    var isPageSizeCompat = false
    var hasComposeResources = false
    archive.use { zip ->
      val evidence = zip?.let { readArchiveEvidence(packageInfo, it, previous, isApk, featureContext::ensureActive) }
      if (!isApk && evidence?.update != null) appListRepository.updateFeatures(listOf(evidence.update))
      val feat = evidence?.flags ?: (packageInfo.getNonArchiveFeatures() or previous)
      if (feat and Features.SPLIT_APKS != 0) emitFeature(VersionedFeature(Features.SPLIT_APKS))
      if (feat and Features.XPOSED_MODULE != 0 || packageInfo.hasXposedModuleMetadata() || evidence?.xposed == true) {
        emitFeature(VersionedFeature(Features.XPOSED_MODULE))
      }
      if (feat and Features.KOTLIN_USED != 0) {
        emitFeature(VersionedFeature(Features.KOTLIN_USED, extras = evidence?.kotlin?.toKotlinDialogEntries() ?: DEFAULT_KOTLIN_PLUGIN_INFO))
      }
      if (evidence != null && evidence.fonts.isNotEmpty()) {
        emitFeature(VersionedFeature(Features.Ext.BUNDLED_FONTS, bundledFonts = evidence.fonts))
      }
      val r8 = evidence?.r8.orEmpty()
      if (feat and Features.AGP != 0 || evidence?.agp != null || r8.isNotEmpty()) {
        emitFeature(
          VersionedFeature(
            Features.AGP,
            evidence?.agp,
            extras = r8.takeIf { it.isNotEmpty() }?.let { mapOf("R8" to formatR8Versions(it)) }
          )
        )
      }
      if (feat and Features.JETPACK_COMPOSE != 0) {
        emitFeature(VersionedFeature(Features.JETPACK_COMPOSE, evidence?.compose))
      }
      if (zip != null) {
        if (OsUtils.atLeastBaklava()) isPageSizeCompat = packageInfo.isPageSizeCompat(zip)
        hasComposeResources = evidence?.hasComposeResources == true
      }
    }
    if (packageInfo.isPlayAppSigning()) {
      emitFeature(VersionedFeature(Features.PLAY_SIGNING))
    }
    if (packageInfo.isPWA()) {
      emitFeature(VersionedFeature(Features.PWA))
    }

    val appFunctions = AppFunctionReader.read(packageInfo)
    if (appFunctions.isNotEmpty()) {
      emitFeature(VersionedFeature(Features.Ext.APP_FUNCTION, appFunctions = appFunctions))
    }

    val appIcons = if (isApk) getArchiveAppIcons(packageInfo) { featureContext.ensureActive() } else getInstalledAppIcons(packageInfo)
    onAppIcons(appIcons)
    if (appIcons.isNotEmpty()) {
      emitFeature(VersionedFeature(Features.Ext.APPLICATION_ICONS))
    }

    if (isPageSizeCompat) {
      emitFeature(VersionedFeature(Features.Ext.ELF_PAGE_SIZE_16KB_COMPAT))
    }

    if (hasComposeResources) {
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

  private data class ArchiveEvidence(
    val flags: Int,
    val update: FeatureUpdate?,
    val kotlin: KotlinBuildMetadata,
    val compose: String?,
    val agp: String?,
    val r8: Set<String>,
    val fonts: List<BundledFontEntry>,
    val hasComposeResources: Boolean,
    val xposed: Boolean
  )

  private fun readArchiveEvidence(
    packageInfo: PackageInfo,
    base: ZipFileCompat,
    previous: Int,
    isApk: Boolean,
    checkCancelled: () -> Unit
  ): ArchiveEvidence {
    val apk = File(requireNotNull(packageInfo.applicationInfo?.sourceDir))
    val splits = packageInfo.evidenceSplits(installed = !isApk)
    val scan = previous and CURRENT_FEATURE_SCAN == 0
    val versions = PackageBuildVersions(
      loadHints = {
        checkCancelled()
        val components = if (isApk) {
          null
        } else {
          installedAppRepository.getPackageInfo(
            packageName = packageInfo.packageName,
            flags = KOTLIN_INFERENCE_PACKAGE_FLAGS,
            resolveFrozenArchiveInfo = false
          )
        }
        KotlinVersionInferenceHints.from(packageInfo, components)
      },
      checkCancelled = checkCancelled
    )
    val r8 = linkedSetOf<String>()
    val fonts = readOptional { BundledFontScanner(packageInfo.packageName, apk.path, base, checkCancelled) }
    var usage = KotlinComposeUsage()
    var failed = false
    var hasPayload = false
    // A later split may supply usage for a version in an earlier member.
    val inspectSet = scan && splits.isNotEmpty()
    fun read(file: File, zip: IZipFile) {
      if (!hasPayload) hasPayload = readOptional { zip.hasComposePayload(checkCancelled) } == true
      if (scan) usage = KotlinComposeEvidenceReader.readUsage(zip, usage, checkCancelled)
      if (inspectSet || usage.kotlinDetected || previous and Features.KOTLIN_USED != 0) {
        versions.readKotlin(file, zip, onR8Dex = { dex -> r8.addAll(R8BuildMetadataDetector.detect(dex, checkCancelled = checkCancelled)) })
      } else {
        readOptional { r8.addAll(R8BuildMetadataDetector.detect(file, zip, checkCancelled = checkCancelled)) }
      }
      if (inspectSet || usage.composeDetected || previous and Features.JETPACK_COMPOSE != 0) {
        versions.readCompose(zip)
      }
    }
    read(apk, base)
    packageInfo.visitEvidenceSplits(base, splits, checkCancelled, { failed = true }) { file, split ->
      read(file, split)
      readOptional { fonts?.scanSplit(file.path, split) }
    }
    checkCancelled()
    val agp = base.readAgpVersion(checkCancelled)
    val update = if (scan) packageInfo.collectFeatures(base, usage, failed, checkCancelled, agp) else null
    val flags = when {
      update == null -> previous
      update.complete -> update.flags
      else -> update.flags or previous
    }
    return ArchiveEvidence(
      flags,
      update,
      versions.kotlin,
      versions.compose,
      agp.version,
      r8,
      fonts?.entries.orEmpty(),
      hasPayload && !failed && readOptional { packageInfo.confirmComposeResources(base, splits, checkCancelled) } == true,
      readOptional { base.getEntry(XPOSED_MODULE_PROP_ENTRY) != null } == true
    )
  }

  private inline fun <T> readOptional(read: () -> T): T? = runCatching {
    read()
  }.getOrElseRecoverable { e ->
    null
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

private val DEFAULT_KOTLIN_PLUGIN_INFO: Map<String, String?> = mapOf("Kotlin" to null)

private const val XPOSED_MODULE_PROP_ENTRY = "META-INF/xposed/module.prop"

private const val KOTLIN_INFERENCE_PACKAGE_FLAGS = PackageManager.GET_ACTIVITIES or
  PackageManager.GET_SERVICES or
  PackageManager.GET_RECEIVERS or
  PackageManager.GET_PROVIDERS or
  PackageManager.GET_INSTRUMENTATION

internal fun KotlinBuildMetadata.toKotlinDialogEntries(): Map<String, String?> {
  return linkedMapOf<String, String?>("Kotlin" to kotlinVersion).apply {
    gradleVersion?.let { version -> put("Gradle", version) }
    javaVersion?.let { version -> put("Java", version) }
  }
}
