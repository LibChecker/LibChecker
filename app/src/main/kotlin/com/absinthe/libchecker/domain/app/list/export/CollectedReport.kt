package com.absinthe.libchecker.domain.app.list.export

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import com.absinthe.libchecker.R
import com.absinthe.libchecker.utils.extensions.getCompileSdkVersion
import com.absinthe.libchecker.utils.extensions.getPackageSize
import com.absinthe.libchecker.utils.extensions.getVersionCode
import java.util.Locale
import timber.log.Timber

private const val SLOW_PACKAGE_THRESHOLD_MS = 1500L

internal data class CollectedReport(val report: ExportReport, val partial: Boolean)

internal suspend fun buildReport(
  context: Context,
  packageSource: ExportPackageSource,
  buildAppExportNativeLibraries: BuildAppExportNativeLibrariesUseCase,
  basePackageInfo: PackageInfo,
  iconEntry: IconEntry?,
  analyzedAt: String,
  profiler: ExportProfiler,
  retryChangedPackage: Boolean = true
): CollectedReport {
  val issues = ExportIssues()
  val reader = ExportPackageReader(packageSource, basePackageInfo, issues)
  val startedAt = SystemClock.elapsedRealtime()
  val packageProfile = PackageExportProfile(basePackageInfo.packageName)
  val packageInfo = profiler.measure(ExportStage.LOAD_PACKAGE_INFO, packageProfile) {
    reader.read("application", PackageManager.GET_META_DATA) ?: basePackageInfo
  }
  val packageManager = context.packageManager
  val unknown = context.getString(R.string.unknown)
  val appInfo = packageInfo.applicationInfo ?: basePackageInfo.applicationInfo
  val appName = appInfo?.let {
    issues.read("label") { it.loadLabel(packageManager).toString() }
  }?.takeIf { it.isNotBlank() } ?: packageInfo.packageName
  val versionName = packageInfo.versionName?.takeIf { it.isNotBlank() } ?: unknown
  val sourceFileName = "${packageInfo.packageName}.apk"

  val nativeLibraries = profiler.measure(ExportStage.NATIVE_LIBS, packageProfile) {
    issues.read("native libraries") { buildAppExportNativeLibraries(packageInfo) }.orEmpty()
  }
  val parsedActions = profiler.measure(ExportStage.INTENT_ACTIONS, packageProfile) {
    parseIntentActions(packageInfo, issues)
  }
  val components = profiler.measure(ExportStage.COMPONENTS, packageProfile) {
    buildComponents(packageInfo, reader, parsedActions)
  }
  val buildFeatures = profiler.measure(ExportStage.BUILD_FEATURES, packageProfile) {
    val source = if (packageInfo.applicationInfo?.sourceDir == null) basePackageInfo else packageInfo
    readExportBuildFeatures(source, issues) { reader.inferenceHints(packageInfo) }
  }
  val signatures = profiler.measure(ExportStage.SIGNATURES, packageProfile) {
    buildSignatures(reader.signing() ?: packageInfo, issues)
  }
  val system = buildTerminalSystem()
  val analysisProfile = profiler.measure(ExportStage.ANALYSIS_PROFILE, packageProfile) {
    installedAppProfile(components, system)
  }

  val durationMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0)
  if (durationMs >= SLOW_PACKAGE_THRESHOLD_MS) {
    Timber.i("LcApps slow package=${packageInfo.packageName} duration=${durationMs}ms ${packageProfile.summary()}")
  }

  val report = ExportReport(
    locale = Locale.getDefault().toLanguageTag(),
    terminalSystem = system,
    analysisProfile = analysisProfile,
    durationMs = durationMs,
    fileName = sourceFileName,
    fileSizeBytes = issues.read("size") { packageInfo.getPackageSize(includeSplits = true) } ?: 0L,
    analyzedAt = analyzedAt,
    apkInfo = ApkInfoExport(
      appName = appName,
      packageName = packageInfo.packageName,
      versionName = versionName,
      versionCode = packageInfo.getVersionCode().toString(),
      minSdk = appInfo?.minSdkVersion?.toString() ?: unknown,
      targetSdk = appInfo?.targetSdkVersion?.toString() ?: unknown,
      compileSdk = packageInfo.getCompileSdkVersion().takeIf { it > 0 }?.toString() ?: unknown,
      icon = iconEntry,
      permissions = (reader.read("permissions", PackageManager.GET_PERMISSIONS) ?: packageInfo).requestedPermissions?.filterNotNull().orEmpty(),
      nativeLibraries = nativeLibraries,
      components = components,
      metaData = MetaDataExport(
        application = buildMetaData(packageInfo.applicationInfo?.metaData),
        components = emptyList()
      ),
      buildFeatures = buildFeatures,
      signatures = signatures,
      sdkSummary = SdkSummaryExport(
        native = emptyList(),
        components = emptyList()
      )
    )
  )
  val replacement = reader.replacement
  if (replacement != null && retryChangedPackage) {
    return buildReport(
      context,
      packageSource,
      buildAppExportNativeLibraries,
      replacement,
      null,
      analyzedAt,
      profiler,
      retryChangedPackage = false
    ).copy(partial = true)
  }
  return CollectedReport(report, issues.missing.isNotEmpty() || iconEntry == null)
}

private fun buildTerminalSystem(): TerminalSystemExport {
  return TerminalSystemExport(
    name = "Android",
    version = Build.VERSION.RELEASE.orEmpty(),
    sdkInt = Build.VERSION.SDK_INT,
    manufacturer = Build.MANUFACTURER.orEmpty(),
    model = Build.MODEL.orEmpty()
  )
}
