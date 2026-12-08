package com.absinthe.libchecker.domain.app.feature

import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.database.entity.FeatureScanStatus
import com.absinthe.libchecker.database.entity.FeatureUpdate
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.domain.app.buildmetadata.DATA_BINDING_VERSION_ENTRIES
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeEvidenceReader
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeUsage
import com.absinthe.libchecker.domain.app.buildmetadata.UsageFailure
import com.absinthe.libchecker.domain.app.buildmetadata.evidenceSplits
import com.absinthe.libchecker.domain.app.buildmetadata.visitEvidenceSplits
import com.absinthe.libchecker.utils.extensions.isSplitsApk
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.util.Properties
import java.util.concurrent.CancellationException
import okio.buffer
import okio.source

object PackageFeatureDetector {
  private fun InputStream.cancellable(checkCancelled: () -> Unit): InputStream = object : FilterInputStream(this) {
    override fun read(): Int {
      checkCancelled()
      return super.read()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
      checkCancelled()
      return `in`.read(buffer, offset, minOf(length, DEFAULT_BUFFER_SIZE))
    }
  }

  private const val AGP_KEYWORD = "androidGradlePluginVersion"

  private const val AGP_KEYWORD2 = "Created-By: Android Gradle "

  private fun readAGPVersion(zipFile: IZipFile, checkCancelled: () -> Unit): String? {
    zipFile.getEntry("META-INF/com/android/build/gradle/app-metadata.properties")?.let { ze ->
      Properties().apply { zipFile.getInputStream(ze).cancellable(checkCancelled).use { load(it) } }
        .getProperty(AGP_KEYWORD)?.let { return it }
    }
    zipFile.getEntry("META-INF/MANIFEST.MF")?.let { ze ->
      zipFile.getInputStream(ze).cancellable(checkCancelled).source().buffer().use {
        while (true) {
          checkCancelled()
          val line = it.readUtf8Line() ?: break
          if (line.startsWith(AGP_KEYWORD2)) return line.removePrefix(AGP_KEYWORD2)
        }
      }
    }
    DATA_BINDING_VERSION_ENTRIES.forEach { name ->
      zipFile.getEntry(name)?.let { ze ->
        zipFile.getInputStream(ze).cancellable(checkCancelled).source().buffer().use { source ->
          return source.readUtf8Line().takeIf { !it.isNullOrBlank() }
        }
      }
    }
    return null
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
    return try {
      ZipFileCompat(File(sourceDir)).use { scanFeatures(it, checkCancelled) }
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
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
    checkCancelled: () -> Unit
  ): FeatureUpdate {
    var features = getNonArchiveFeatures()
    var complete = !splitReadFailed && UsageFailure.READ !in usage.failures
    if (usage.kotlinDetected) features = features or Features.KOTLIN_USED
    checkCancelled()
    try {
      if (!readAGPVersion(zipFile, checkCancelled).isNullOrBlank()) features = features or Features.AGP
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      complete = false
    }
    try {
      if (zipFile.getEntry("META-INF/xposed/module.prop") != null) features = features or Features.XPOSED_MODULE
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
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
