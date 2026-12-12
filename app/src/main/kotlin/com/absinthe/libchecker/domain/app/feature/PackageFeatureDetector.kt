package com.absinthe.libchecker.domain.app.feature

import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.database.entity.FeatureScanStatus
import com.absinthe.libchecker.database.entity.FeatureUpdate
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.domain.app.buildmetadata.AgpVersionRead
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeEvidenceReader
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeUsage
import com.absinthe.libchecker.domain.app.buildmetadata.UsageFailure
import com.absinthe.libchecker.domain.app.buildmetadata.evidenceSplits
import com.absinthe.libchecker.domain.app.buildmetadata.readAgpVersion
import com.absinthe.libchecker.domain.app.buildmetadata.visitEvidenceSplits
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.isSplitsApk
import java.io.File

object PackageFeatureDetector {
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
      if (zipFile.getEntry("META-INF/xposed/module.prop") != null) features = features or Features.XPOSED_MODULE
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
