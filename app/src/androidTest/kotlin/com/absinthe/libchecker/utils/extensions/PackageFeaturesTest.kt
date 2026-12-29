package com.absinthe.libchecker.utils.extensions

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.buildmetadata.ComposeResourcesDetector.hasComposeMultiplatformResources
import com.absinthe.libchecker.domain.app.feature.FeatureScanStatus
import com.absinthe.libchecker.domain.app.feature.Features
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.getFeatures
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.probeFeature
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.scanFeatures
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageFeaturesTest {
  @Test
  fun metadataAndSplitFiltersNeverOpenArchives() {
    val info = packageInfo().apply {
      applicationInfo!!.metaData = Bundle().apply {
        putBoolean("xposedmodule", true)
        putString("org.chromium.webapk.shell_apk.test", "test")
      }
      applicationInfo!!.splitSourceDirs = arrayOf("split.apk")
    }
    for (flag in listOf(Features.PWA, Features.SPLIT_APKS, Features.XPOSED_MODULE)) {
      assertEquals(true, info.probeFeature(flag, openArchive = { throw AssertionError("Unexpected archive read") }))
    }
  }

  @Test
  fun exactMarkersSkipUnrelatedLookupsAndDexStreams() {
    val agp = "META-INF/com/android/build/gradle/app-metadata.properties"
    val markers = mapOf(
      Features.KOTLIN_USED to "kotlin/kotlin.kotlin_builtins",
      Features.JETPACK_COMPOSE to "META-INF/androidx.compose.runtime_runtime.version",
      Features.AGP to agp,
      Features.XPOSED_MODULE to "META-INF/xposed/module.prop"
    )
    for ((flag, marker) in markers) {
      val archive = TrackingZip(listOf(marker, "classes.dex"))
      val zip = object : IZipFile by archive {
        override fun getEntry(name: String): ZipEntry? {
          if (flag != Features.KOTLIN_USED || name != "kotlin-tooling-metadata.json") assertEquals(marker, name)
          return archive.getEntry(name)
        }

        override fun getInputStream(entry: ZipEntry): InputStream {
          assertEquals(agp, entry.name)
          return "androidGradlePluginVersion=9.1.0".byteInputStream()
        }
      }
      assertEquals(true, packageInfo().probeFeature(flag, openArchive = { zip }))
      assertEquals(0, archive.entryEnumerations)
    }
  }

  @Test
  fun failedEvidenceIsNotANegativeAndComposeNeverSearchesForKotlinRuntime() {
    val info = packageInfo()
    val dex = TrackingZip(listOf("classes.dex"))
    assertNull(info.probeFeature(Features.JETPACK_COMPOSE, openArchive = { dex }))
    assertEquals(1, dex.dexOpens)
    assertEquals(1, dex.entryEnumerations)
    assertNull(info.probeFeature(Features.KOTLIN_USED, openArchive = { dex }))
    assertNull(info.probeFeature(Features.AGP, openArchive = { throw IOException("unreadable") }))
    assertNull(info.probeFeature(Features.COMPOSE_MULTIPLATFORM_RESOURCES, openArchive = { TrackingZip(listOf("assets/composeResources/file")) }))
    assertEquals(false, info.probeFeature(Features.JETPACK_COMPOSE, openArchive = { TrackingZip(emptyList()) }))
    assertThrows(CancellationException::class.java) {
      info.probeFeature(Features.KOTLIN_USED, openArchive = { throw CancellationException() })
    }
  }

  @Test
  fun singleFeatureProbesMatchIndependentFullScansOnInstalledApk() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val info = context.packageManager.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_META_DATA)
    val flags = listOf(Features.PWA, Features.SPLIT_APKS, Features.AGP, Features.XPOSED_MODULE, Features.KOTLIN_USED, Features.JETPACK_COMPOSE)
    val expected = info.getFeatures()

    // Six independent feature filters, not one combined mask query. Exclude
    // inventory/metadata acquisition and page record (including ABI) construction.
    fun sample(optimized: Boolean, pair: Int) {
      var archives = 0
      var dexStreams = 0
      var lists = 0
      fun open(file: File): IZipFile {
        archives++
        val zip = ZipFileCompat(file)
        return object : IZipFile by zip {
          override fun getZipEntries() = zip.getZipEntries().also { lists++ }
          override fun getInputStream(entry: ZipEntry): InputStream {
            if (entry.name.endsWith(".dex")) dexStreams++
            return zip.getInputStream(entry)
          }
        }
      }
      val start = SystemClock.elapsedRealtimeNanos()
      val hits = flags.map { flag ->
        if (optimized) {
          info.probeFeature(flag, ::open)
        } else {
          open(File(info.applicationInfo!!.sourceDir)).use { info.getFeatures(it) and flag != 0 }
        }
      }
      val wallUs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000
      assertEquals(flags.map { expected and it != 0 }, hits)
      if (pair == 0) return
      val path = if (optimized) "optimized" else "baseline"
      val line = "LCBench scenario=feature_filters package=${info.packageName} queries=${flags.size} pair=$pair path=$path wallUs=$wallUs archives=$archives lists=$lists dexStreams=$dexStreams"
      InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "$line\n") })
    }
    sample(false, 0)
    sample(true, 0)
    for (pair in 1..4) {
      sample(pair % 2 == 0, pair)
      sample(pair % 2 != 0, pair)
    }
  }

  @Test
  fun exactEntriesAvoidEnumerationAndSurviveAnIndependentAgpFailure() {
    val archive = TrackingZip(listOf("kotlin/kotlin.kotlin_builtins", "META-INF/androidx.compose.runtime_runtime.version", "classes.dex"))
    val zip = object : IZipFile by archive {
      override fun getEntry(name: String): ZipEntry? {
        if (name.endsWith("app-metadata.properties")) throw java.io.IOException("Damaged AGP metadata")
        return archive.getEntry(name)
      }

      override fun getInputStream(entry: ZipEntry): InputStream = throw AssertionError("Unexpected content read: ${entry.name}")

      override fun close(): Unit = throw AssertionError("Caller owns the archive")
    }
    val result = packageInfo().scanFeatures(zip)
    assertEquals(Features.KOTLIN_USED or Features.JETPACK_COMPOSE, result.flags)
    assertEquals(FeatureScanStatus.RETRY, result.status)
    assertEquals(0, archive.entryEnumerations)
  }

  @Test
  fun metadataDeterminesBothFeaturesInSingleEntryEnumerationWithoutOpeningDex() {
    val zip = TrackingZip(listOf("META-INF/app.kotlin_module", "META-INF/androidx.compose.ui_ui.version", "classes.dex"))
    val features = packageInfo().getFeatures(zip)
    assertTrue(features and Features.KOTLIN_USED != 0)
    assertTrue(features and Features.JETPACK_COMPOSE != 0)
    assertEquals(0, zip.dexOpens)
    assertEquals(1, zip.entryEnumerations)
  }

  @Test
  fun composeResourcesRequiresPayloadAndOwnRuntimeEvidenceAcrossApks() {
    fun PackageInfo.hasResourcesInMatchingSet(zips: List<IZipFile>) = hasComposeMultiplatformResources({ test -> zips.any(test) }) { true }
    val baseZip = TrackingZip(listOf("classes.dex"))
    val resourceSplitZip = TrackingZip(listOf("assets/composeResources/example.generated.resources/files/config.json"))
    val piWithProvider = packageInfo().apply {
      packageName = "com.example.resources"
      providers = arrayOf(
        ProviderInfo().apply {
          name = "org.jetbrains.compose.resources.AndroidContextProvider"
        }
      )
    }
    assertTrue(piWithProvider.hasResourcesInMatchingSet(listOf(baseZip, resourceSplitZip)))
    assertEquals(0, baseZip.dexOpens)
    assertEquals(0, resourceSplitZip.dexOpens)

    assertFalse(piWithProvider.hasResourcesInMatchingSet(listOf(baseZip)))
    assertFalse(
      piWithProvider.hasResourcesInMatchingSet(
        listOf(TrackingZip(listOf("assets/composeResources/", "assets/composeResources/example/")))
      )
    )
    assertFalse(
      piWithProvider.hasResourcesInMatchingSet(
        listOf(TrackingZip(listOf("assets/composeresources/example/files/config.json")))
      )
    )

    val piWithoutProvider = packageInfo().apply {
      packageName = "com.example.no-provider"
      providers = null
    }
    assertFalse(piWithoutProvider.hasResourcesInMatchingSet(listOf(resourceSplitZip)))
  }

  @Test
  fun unresolvedComposeStillScansDexAndPreservesKotlinOnCorruption() {
    val zip = TrackingZip(listOf("kotlin/kotlin.kotlin_builtins", "classes.dex"))
    val features = packageInfo().getFeatures(zip)
    assertTrue(features and Features.KOTLIN_USED != 0)
    assertEquals(0, features and Features.JETPACK_COMPOSE)
    assertEquals(1, zip.dexOpens)
    assertEquals(1, zip.entryEnumerations)
  }

  @Test
  fun cancellationIsNotConvertedToMissingFeatures() {
    assertThrows(CancellationException::class.java) {
      packageInfo().getFeatures(TrackingZip(listOf("classes.dex"))) { throw CancellationException() }
    }
    assertThrows(CancellationException::class.java) {
      packageInfo().getFeatures { throw CancellationException() }
    }
  }

  private fun packageInfo() = PackageInfo().apply {
    applicationInfo = ApplicationInfo().apply { sourceDir = "/missing.apk" }
  }

  private class TrackingZip(names: List<String>) : IZipFile {
    private val entries = names.map(::ZipEntry)
    var dexOpens = 0
    var entryEnumerations = 0
    override fun getZipEntries() = Collections.enumeration(entries).also { entryEnumerations++ }
    override fun getEntry(name: String) = entries.find { it.name == name }
    override fun getInputStream(entry: ZipEntry): InputStream {
      if (entry.name.endsWith(".dex")) dexOpens++
      return ByteArrayInputStream(byteArrayOf())
    }
    override fun close() = Unit
  }
}
