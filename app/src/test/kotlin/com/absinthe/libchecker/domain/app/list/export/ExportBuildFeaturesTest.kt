package com.absinthe.libchecker.domain.app.list.export

import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.InstrumentationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.database.entity.CURRENT_FEATURE_SCAN
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeUsage
import com.absinthe.libchecker.domain.app.buildmetadata.readAgpVersion
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.collectFeatures
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.scanFeatures
import com.absinthe.libchecker.utils.JsonUtil
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef
import com.android.tools.smali.dexlib2.immutable.ImmutableDexFile
import com.android.tools.smali.dexlib2.writer.pool.DexPool
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class ExportBuildFeaturesTest {
  @get:Rule
  val folder = TemporaryFolder()

  @Test
  fun keepsDexOnlyUsageAndOmitsUnknownVersionsDespiteDamagedSiblingDex() = runBlocking {
    val apk = archive(
      "classes.dex" to dex("Lkotlin/Test;"),
      "classes2.dex" to byteArrayOf(1),
      "classes3.dex" to dex("Landroidx/compose/Test;")
    )
    val issues = ExportIssues()
    val features = readExportBuildFeatures(packageInfo(apk), issues) { null }
    assertTrue("usage" in issues.missing)
    assertEquals(setOf("kotlinDetected", "composeDetected"), fields(features).keys)
    assertTrue(features.kotlinDetected)
    assertTrue(features.composeDetected)
    assertListMatches(apk, features)
  }

  @Test
  fun preservesToolingAndAgpWhenComposeFallsBackToAnotherVersionEntry() = runBlocking {
    val apk = archive(
      "kotlin-tooling-metadata.json" to """{"buildSystem":"Gradle","buildSystemVersion":"8.14","buildPlugin":"org.jetbrains.kotlin.gradle.plugin.KotlinAndroidPluginWrapper","buildPluginVersion":"2.3.20","projectTargets":[]}""".toByteArray(),
      "META-INF/androidx.compose.runtime_runtime.version" to ByteArray(4097) { 65 },
      "META-INF/androidx.compose.ui_ui.version" to "1.7.0".toByteArray(),
      "META-INF/com/android/build/gradle/app-metadata.properties" to "androidGradlePluginVersion=8.9.0".toByteArray()
    )
    val issues = ExportIssues()
    var hintsRequested = false
    val features = readExportBuildFeatures(packageInfo(apk), issues) {
      hintsRequested = true
      null
    }
    assertFalse(hintsRequested)
    assertListMatches(apk, features)
    assertEquals(setOf("Compose version"), issues.missing)
    assertEquals(
      mapOf(
        "kotlinDetected" to true,
        "kotlinVersion" to "2.3.20",
        "gradleVersion" to "8.14",
        "composeDetected" to true,
        "composeVersion" to "1.7.0",
        "agpVersion" to "8.9.0"
      ),
      fields(features)
    )
  }

  @Test
  fun blankAgpEntriesFallThroughAndRefreshOlderFeatureMasks() = runBlocking {
    val apk = archive(
      "META-INF/com/android/build/gradle/app-metadata.properties" to "androidGradlePluginVersion= ".toByteArray(),
      "META-INF/androidx.databinding_viewbinding.version" to byteArrayOf(),
      "META-INF/androidx.databinding_library.version" to "8.7.0".toByteArray()
    )
    val issues = ExportIssues()
    val info = packageInfo(apk)
    val export = readExportBuildFeatures(info, issues) { null }
    val scan = info.scanFeatures()
    assertEquals("8.7.0", export.agpVersion)
    assertFalse("AGP version" in issues.missing)
    assertTrue(scan.complete)
    assertTrue(scan.storedFlags and Features.AGP != 0)
    assertTrue(scan.storedFlags and CURRENT_FEATURE_SCAN != 0)
    assertEquals(0, scan.storedFlags and ((1 shl 29) or (1 shl 30)))
  }

  @Test
  fun unreadableAgpMetadataKeepsLowerPriorityEvidenceAndRemainsRetryable() = runBlocking {
    val apk = archive(
      "META-INF/com/android/build/gradle/app-metadata.properties" to "androidGradlePluginVersion=\\uZZZZ".toByteArray(),
      "META-INF/MANIFEST.MF" to "Created-By: Android Gradle 4.2.2\n".toByteArray()
    )
    val issues = ExportIssues()
    val info = packageInfo(apk)
    val export = readExportBuildFeatures(info, issues) { null }
    val scan = info.scanFeatures()
    assertEquals("4.2.2", export.agpVersion)
    assertTrue("AGP version" in issues.missing)
    assertTrue(scan.needsRetry)
    assertEquals(0, scan.storedFlags and CURRENT_FEATURE_SCAN)
    assertTrue(scan.flags and Features.AGP != 0)

    ZipFileCompat(apk).use { zip ->
      val agp = zip.readAgpVersion()
      val borrowed = object : IZipFile by zip {
        override fun getEntry(name: String): ZipEntry? {
          if (name.endsWith("app-metadata.properties") || name.endsWith("MANIFEST.MF")) throw AssertionError("AGP metadata read twice")
          return zip.getEntry(name)
        }
      }
      assertEquals(scan, info.collectFeatures(borrowed, KotlinComposeUsage(), false, {}, agp))
    }
  }

  @Test
  fun missingArchiveUsesLegacyDefaultsAndMarksReportPartial() = runBlocking {
    val issues = ExportIssues()
    val features = readExportBuildFeatures(PackageInfo(), issues) { null }
    assertTrue(issues.missing.isNotEmpty())
    assertEquals(mapOf("kotlinDetected" to false, "composeDetected" to false), fields(features))
  }

  @Test
  fun cancellationDuringLazyInferenceEscapesInsteadOfReturningPartialMetadata() = runBlocking {
    val apk = archive("kotlin/kotlin.kotlin_builtins" to byteArrayOf())
    val issues = ExportIssues()
    var propagated = false
    val job = launch {
      runCatching {
        readExportBuildFeatures(packageInfo(apk), issues) {
          cancel()
          null
        }
      }.onFailure { cancelled ->
        if (cancelled !is CancellationException) throw cancelled
        propagated = true
        throw cancelled
      }
    }
    job.join()
    assertTrue(propagated)
    assertTrue(issues.missing.isEmpty())
  }

  @Test
  fun reusesFocusedAliasTargetsAndQueriesOnlyInstrumentationForInference() = runBlocking {
    val base = PackageInfo().apply {
      packageName = "example"
      applicationInfo = ApplicationInfo().apply { className = ".App" }
    }
    val calls = mutableListOf<Int>()
    val source = object : ExportPackageSource {
      override fun archive(path: String, flags: Int): PackageInfo? = error("Unexpected archive fallback")
      override fun query(packageName: String, flags: Int): PackageInfo {
        calls.add(flags)
        return PackageInfo().apply {
          this.packageName = packageName
          if (flags == PackageManager.GET_INSTRUMENTATION) {
            instrumentation = arrayOf(InstrumentationInfo().apply { name = "Runner" })
          } else {
            activities = arrayOf(
              ActivityInfo().apply {
                name = ".Alias"
                targetActivity = ".Main"
              }
            )
          }
        }
      }
    }
    val reader = ExportPackageReader(source, base, ExportIssues())
    reader.components("activities", PackageManager.GET_ACTIVITIES)
    val hints = reader.inferenceHints(base)
    assertEquals(setOf("example.App", "example.Alias", "example.Main", "example.Runner"), hints.entryPointClassNames)
    assertEquals(listOf(PackageManager.GET_ACTIVITIES or PackageManager.GET_META_DATA, PackageManager.GET_INSTRUMENTATION), calls)
  }

  private fun packageInfo(apk: File) = PackageInfo().apply {
    packageName = "example"
    applicationInfo = ApplicationInfo().apply { sourceDir = apk.path }
  }

  private fun assertListMatches(apk: File, export: BuildFeaturesExport) {
    val flags = packageInfo(apk).scanFeatures().flags
    assertEquals(export.kotlinDetected, flags and Features.KOTLIN_USED != 0)
    assertEquals(export.composeDetected, flags and Features.JETPACK_COMPOSE != 0)
    assertEquals(export.agpVersion != null, flags and Features.AGP != 0)
  }

  private fun fields(features: BuildFeaturesExport) = JsonUtil.json.encodeToJsonElement(features).jsonObject.mapValues { (_, value) ->
    val primitive = value.jsonPrimitive
    if (primitive.isString) primitive.content else primitive.boolean
  }

  private fun dex(type: String): ByteArray {
    val file = folder.newFile()
    val definition = ImmutableClassDef(type, 1, "Ljava/lang/Object;", null, null, null, null, null)
    DexPool.writeTo(file.path, ImmutableDexFile(Opcodes.getDefault(), listOf(definition)))
    return file.readBytes()
  }

  private fun archive(vararg entries: Pair<String, ByteArray>): File = folder.newFile().apply {
    ZipOutputStream(outputStream()).use { zip ->
      entries.forEach { (name, bytes) ->
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
      }
    }
  }
}
