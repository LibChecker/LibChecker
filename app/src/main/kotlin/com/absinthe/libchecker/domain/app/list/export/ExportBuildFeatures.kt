package com.absinthe.libchecker.domain.app.list.export

import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeEvidenceReader
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinVersionInferenceHints
import com.absinthe.libchecker.domain.app.buildmetadata.UsageFailure
import com.absinthe.libchecker.domain.app.buildmetadata.readAgpVersion
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun readExportBuildFeatures(
  sourceDir: String?,
  issues: ExportIssues,
  loadHints: () -> KotlinVersionInferenceHints?
): BuildFeaturesExport {
  val context = currentCoroutineContext()
  context.ensureActive()
  val checkCancelled = context::ensureActive
  val features = issues.read("build metadata") {
    val apk = File(requireNotNull(sourceDir))
    ZipFileCompat(apk).use { zip ->
      val usage = KotlinComposeEvidenceReader.readUsage(zip, checkCancelled)
      if (UsageFailure.READ in usage.failures) issues.missing.add("usage")
      if (UsageFailure.BUDGET in usage.failures) issues.missing.add("usage scan budget")
      val kotlin = KotlinComposeEvidenceReader.readKotlinMetadata(
        apk = apk,
        zip = zip,
        inferVersion = usage.kotlinDetected,
        loadInferenceHints = {
          checkCancelled()
          loadHints()
        },
        checkCancelled = checkCancelled,
        onReadFailure = { issues.missing.add("Kotlin metadata") }
      )
      val compose = KotlinComposeEvidenceReader.readComposeVersion(
        zip,
        checkCancelled,
        onReadFailure = { issues.missing.add("Compose version") }
      )
      BuildFeaturesExport(
        kotlinDetected = usage.kotlinDetected,
        kotlinVersion = kotlin.kotlinVersion,
        gradleVersion = kotlin.gradleVersion,
        composeDetected = usage.composeDetected,
        composeVersion = compose?.value,
        agpVersion = issues.read("AGP version") { zip.readAgpVersion() },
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
