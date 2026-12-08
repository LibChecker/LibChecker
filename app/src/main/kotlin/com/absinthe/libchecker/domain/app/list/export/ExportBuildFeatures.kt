package com.absinthe.libchecker.domain.app.list.export

import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.buildmetadata.COMPOSE_VERSION_ENTRIES
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinBuildMetadataDetector
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinUsageDetector
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinVersionInferenceHints
import com.absinthe.libchecker.domain.app.buildmetadata.readAgpVersion
import com.absinthe.libchecker.domain.app.buildmetadata.readFirstPresentLine
import java.io.File

private const val KOTLIN_TOOLING_METADATA_ENTRY = "kotlin-tooling-metadata.json"
internal fun buildBuildFeatures(packageInfo: PackageInfo, issues: ExportIssues): BuildFeaturesExport {
  val buildMetadata = readBuildMetadata(packageInfo, issues)
  return BuildFeaturesExport(
    kotlinDetected = buildMetadata.kotlinDetected,
    kotlinVersion = buildMetadata.kotlinVersion,
    gradleVersion = buildMetadata.gradleVersion,
    composeDetected = buildMetadata.composeDetected,
    composeVersion = buildMetadata.composeVersion,
    agpVersion = buildMetadata.agpVersion,
    appMetadataVersion = null
  )
}

private fun readBuildMetadata(packageInfo: PackageInfo, issues: ExportIssues): BuildMetadataExport {
  val sourceDir = packageInfo.applicationInfo?.sourceDir ?: return BuildMetadataExport()
  return issues.read("build metadata") {
    val sourceFile = File(sourceDir)
    ZipFileCompat(sourceFile).use { zip ->
      val kotlinDetected =
        zip.getEntry(KOTLIN_TOOLING_METADATA_ENTRY) != null ||
          zip.getEntry("kotlin/kotlin.kotlin_builtins") != null ||
          zip.getEntry("META-INF/services/kotlinx.coroutines.CoroutineExceptionHandler") != null ||
          zip.getEntry("META-INF/services/kotlinx.coroutines.internal.MainDispatcherFactory") != null ||
          KotlinBuildMetadataDetector.hasKotlinModuleMetadata(zip) ||
          KotlinUsageDetector.hasKotlinRuntimeEvidenceInClassDex(zip)
      val kotlinInfo = KotlinBuildMetadataDetector.detect(
        apk = sourceFile,
        zip = zip,
        inferVersion = kotlinDetected,
        inferenceHints = KotlinVersionInferenceHints.from(packageInfo)
      )
      val composeVersion = zip.readFirstPresentLine(COMPOSE_VERSION_ENTRIES)
      val composeDetected = composeVersion != null || zip.getZipEntries().asSequence().any { entry ->
        val fileName = entry.name.substringAfterLast('/')
        entry.isDirectory.not() &&
          (fileName.startsWith("androidx.compose.ui") || fileName.startsWith("androidx.compose.material")) &&
          fileName.endsWith(".version")
      }

      BuildMetadataExport(
        kotlinDetected = kotlinDetected,
        kotlinVersion = kotlinInfo.kotlinVersion,
        gradleVersion = kotlinInfo.gradleVersion,
        composeDetected = composeDetected,
        composeVersion = composeVersion,
        agpVersion = zip.readAgpVersion()
      )
    }
  } ?: BuildMetadataExport()
}

private data class BuildMetadataExport(
  val kotlinDetected: Boolean = false,
  val kotlinVersion: String? = null,
  val gradleVersion: String? = null,
  val composeDetected: Boolean = false,
  val composeVersion: String? = null,
  val agpVersion: String? = null
)
