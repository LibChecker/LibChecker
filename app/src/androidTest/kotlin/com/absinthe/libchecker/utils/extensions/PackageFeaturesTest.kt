package com.absinthe.libchecker.utils.extensions

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ProviderInfo
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.database.entity.FeatureScanStatus
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.domain.app.buildmetadata.ComposeResourcesDetector.hasComposeMultiplatformResources
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.getFeatures
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.scanFeatures
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Collections
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageFeaturesTest {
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
