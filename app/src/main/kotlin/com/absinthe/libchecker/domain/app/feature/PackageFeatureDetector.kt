package com.absinthe.libchecker.domain.app.feature

import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.database.entity.FeatureScanStatus
import com.absinthe.libchecker.database.entity.FeatureUpdate
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.domain.app.buildmetadata.AgpVersionRead
import com.absinthe.libchecker.domain.app.buildmetadata.ComposeResourcesDetector.probeComposeResources
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeEvidenceReader
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeUsage
import com.absinthe.libchecker.domain.app.buildmetadata.UsageFailure
import com.absinthe.libchecker.domain.app.buildmetadata.UsageTarget
import com.absinthe.libchecker.domain.app.buildmetadata.evidenceSplits
import com.absinthe.libchecker.domain.app.buildmetadata.readAgpVersion
import com.absinthe.libchecker.domain.app.buildmetadata.visitEvidenceSplits
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import com.absinthe.libchecker.utils.extensions.isSplitsApk
import java.io.File

object PackageFeatureDetector {
  private const val XPOSED_ENTRY = "META-INF/xposed/module.prop"

  // A single installed-app filter is not a complete, persistable feature scan.
  // Null means evidence was inaccessible or exceeded the reader's budget.
  internal fun PackageInfo.probeFeature(
    flag: Int,
    openArchive: (File) -> IZipFile = ::ZipFileCompat,
    checkCancelled: () -> Unit = {}
  ): Boolean? {
    checkCancelled()
    if (isArchivedPackage() || applicationInfo == null) return null
    return runCatching {
      when (flag) {
        Features.PWA -> return@runCatching isPWA()
        Features.SPLIT_APKS -> return@runCatching isSplitsApk() || evidenceSplits(installed = true).isNotEmpty()
        Features.XPOSED_MODULE -> if (hasXposedModuleMetadata()) return@runCatching true
      }
      val base = applicationInfo?.sourceDir ?: return@runCatching null
      openArchive(File(base)).use { zip ->
        when (flag) {
          Features.AGP -> zip.readAgpVersion(checkCancelled).let { result ->
            (result.version != null).takeIf { it || result.complete }
          }

          Features.XPOSED_MODULE -> zip.getEntry(XPOSED_ENTRY) != null

          Features.KOTLIN_USED -> probeUsage(zip, UsageTarget.KOTLIN, openArchive, checkCancelled)

          Features.JETPACK_COMPOSE -> probeUsage(zip, UsageTarget.COMPOSE, openArchive, checkCancelled)

          Features.COMPOSE_MULTIPLATFORM_RESOURCES -> probeComposeResources(zip, checkCancelled)

          else -> error("Unsupported feature flag: $flag")
        }
      }
    }.getOrElseRecoverable { null }.also { checkCancelled() }
  }

  private fun PackageInfo.probeUsage(
    base: IZipFile,
    target: UsageTarget,
    openArchive: (File) -> IZipFile,
    checkCancelled: () -> Unit
  ): Boolean? {
    var usage = KotlinComposeEvidenceReader.readUsage(base, KotlinComposeUsage(), checkCancelled, target)
    fun detected() = if (target == UsageTarget.KOTLIN) usage.kotlinDetected else usage.composeDetected
    if (detected()) return true
    var incomplete = false
    visitEvidenceSplits(base, evidenceSplits(installed = true), checkCancelled, { incomplete = true }, { !detected() }, openArchive) { _, split ->
      usage = KotlinComposeEvidenceReader.readUsage(split, usage, checkCancelled, target)
    }
    return detected().takeIf { it || (!incomplete && usage.failures.isEmpty()) }
  }

  /**
   * Check if an app contains Play App Signing
   * @return True if contains Play App Signing
   */
  fun PackageInfo.isPlayAppSigning(): Boolean {
    val metaData = applicationInfo?.metaData ?: return false
    return metaData.getString("com.android.stamp.type") == "STAMP_TYPE_DISTRIBUTION_APK" &&
      metaData.getString("com.android.stamp.source") == "https://play.google.com/store"
  }

  /**
   * Check if an app is PWA
   * @return True if is PWA
   */
  fun PackageInfo.isPWA(): Boolean {
    return applicationInfo?.metaData?.keySet()
      ?.any { it.startsWith("org.chromium.webapk.shell_apk") } == true
  }

  /**
   * Get features of an app
   * @return Features
   */
  fun PackageInfo.getFeatures(checkCancelled: () -> Unit = {}): Int = scanFeatures(checkCancelled).flags

  internal fun PackageInfo.scanFeatures(checkCancelled: () -> Unit = {}): FeatureUpdate {
    checkCancelled()
    val sourceDir = applicationInfo?.sourceDir ?: return featureUpdate(getNonArchiveFeatures(), FeatureScanStatus.RETRY)
    return runCatching {
      ZipFileCompat(File(sourceDir)).use { scanFeatures(it, checkCancelled) }
    }.getOrElseRecoverable { e ->
      featureUpdate(getNonArchiveFeatures(), FeatureScanStatus.RETRY)
    }
  }

  private fun PackageInfo.featureUpdate(flags: Int, status: FeatureScanStatus) = FeatureUpdate(packageName.orEmpty(), firstInstallTime, lastUpdateTime, flags, status)

  fun PackageInfo.getFeatures(zipFile: IZipFile, checkCancelled: () -> Unit = {}): Int = scanFeatures(zipFile, checkCancelled).flags

  internal fun PackageInfo.scanFeatures(zipFile: IZipFile, checkCancelled: () -> Unit = {}): FeatureUpdate {
    checkCancelled()
    if (applicationInfo?.sourceDir == null) return featureUpdate(getNonArchiveFeatures(), FeatureScanStatus.RETRY)
    var usage = KotlinComposeEvidenceReader.readUsage(zipFile, checkCancelled)
    var failed = false
    if (!usage.kotlinDetected || !usage.composeDetected) {
      visitEvidenceSplits(zipFile, evidenceSplits(installed = true), checkCancelled, { failed = true }) { _, split ->
        usage = KotlinComposeEvidenceReader.readUsage(split, usage, checkCancelled)
      }
    }
    return collectFeatures(zipFile, usage, failed, checkCancelled)
  }

  internal fun PackageInfo.collectFeatures(
    zipFile: IZipFile,
    usage: KotlinComposeUsage,
    splitReadFailed: Boolean,
    checkCancelled: () -> Unit,
    agp: AgpVersionRead = zipFile.readAgpVersion(checkCancelled)
  ): FeatureUpdate {
    var features = getNonArchiveFeatures()
    var complete = !splitReadFailed && UsageFailure.READ !in usage.failures && agp.complete
    if (usage.kotlinDetected) features = features or Features.KOTLIN_USED
    if (agp.version != null) features = features or Features.AGP
    checkCancelled()
    runCatching {
      if (zipFile.getEntry(XPOSED_ENTRY) != null) features = features or Features.XPOSED_MODULE
    }.getOrElseRecoverable { e ->
      complete = false
    }
    if (usage.composeDetected) features = features or Features.JETPACK_COMPOSE
    checkCancelled()
    val status = when {
      !complete -> FeatureScanStatus.RETRY
      UsageFailure.BUDGET in usage.failures -> FeatureScanStatus.BUDGET_EXHAUSTED
      else -> FeatureScanStatus.COMPLETE
    }
    return featureUpdate(features, status)
  }

  internal fun PackageInfo.getNonArchiveFeatures(): Int {
    var features = 0
    if (isSplitsApk()) features = features or Features.SPLIT_APKS
    if (hasXposedModuleMetadata()) features = features or Features.XPOSED_MODULE
    if (isPlayAppSigning()) features = features or Features.PLAY_SIGNING
    if (isPWA()) features = features or Features.PWA
    return features
  }

  internal fun PackageInfo.hasXposedModuleMetadata(): Boolean {
    val metadata = applicationInfo?.metaData ?: return false
    return metadata.getBoolean("xposedmodule") || metadata.containsKey("xposedminversion")
  }
}
