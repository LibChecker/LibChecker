package com.absinthe.libchecker.domain.app.list.export

import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeEvidenceReader
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeUsage
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinVersionInferenceHints
import com.absinthe.libchecker.domain.app.buildmetadata.PackageBuildVersions
import com.absinthe.libchecker.domain.app.buildmetadata.UsageFailure
import com.absinthe.libchecker.domain.app.buildmetadata.ZipBuildInput
import com.absinthe.libchecker.domain.app.buildmetadata.evidenceSplits
import com.absinthe.libchecker.domain.app.buildmetadata.readAgpVersion
import com.absinthe.libchecker.domain.app.buildmetadata.visitEvidenceSplits
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun readExportBuildFeatures(
  packageInfo: PackageInfo,
  issues: ExportIssues,
  loadHints: () -> KotlinVersionInferenceHints?
): BuildFeaturesExport {
  val context = currentCoroutineContext()
  context.ensureActive()
  val checkCancelled = context::ensureActive
  val features = issues.read("build metadata") {
    val apk = File(requireNotNull(packageInfo.applicationInfo?.sourceDir))
    val splits = packageInfo.evidenceSplits(installed = true)
    val versions = PackageBuildVersions(loadHints, checkCancelled)
    var usage = KotlinComposeUsage()
    fun read(zip: IZipFile) {
      val input = ZipBuildInput(zip)
      usage = KotlinComposeEvidenceReader.readUsage(input, usage, checkCancelled)
      versions.readKotlin(
        input,
        inferVersion = usage.kotlinDetected || splits.isNotEmpty(),
        onReadFailure = { issues.missing.add("Kotlin metadata") }
      )
      versions.readCompose(input) { issues.missing.add("Compose version") }
    }
    ZipFileCompat(apk).use { zip ->
      read(zip)
      packageInfo.visitEvidenceSplits(zip, splits, checkCancelled, { issues.missing.add("split APK") }) { _, split -> read(split) }
      if (UsageFailure.READ in usage.failures) issues.missing.add("usage")
      if (UsageFailure.BUDGET in usage.failures) issues.missing.add("usage scan budget")
      val kotlin = versions.kotlin
      val agp = ZipBuildInput(zip).readAgpVersion(checkCancelled)
      if (!agp.complete) issues.missing.add("AGP version")
      BuildFeaturesExport(
        kotlinDetected = usage.kotlinDetected,
        kotlinVersion = kotlin.kotlinVersion.takeIf { usage.kotlinDetected },
        gradleVersion = kotlin.gradleVersion,
        composeDetected = usage.composeDetected,
        composeVersion = versions.compose,
        agpVersion = agp.version,
        appMetadataVersion = null
      )
    }
  }
  context.ensureActive()
  return features ?: BuildFeaturesExport(
    kotlinDetected = false,
    kotlinVersion = null,
    gradleVersion = null,
    composeDetected = false,
    composeVersion = null,
    agpVersion = null,
    appMetadataVersion = null
  )
}
