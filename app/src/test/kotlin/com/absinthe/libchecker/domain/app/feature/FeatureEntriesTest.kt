package com.absinthe.libchecker.domain.app.feature

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.buildmetadata.ComposeResourceEvidence
import com.absinthe.libchecker.domain.app.buildmetadata.KotlinComposeEvidenceReader
import com.absinthe.libchecker.domain.app.buildmetadata.ZipBuildInput
import com.absinthe.libchecker.domain.app.buildmetadata.readAgpVersion
import com.absinthe.libchecker.utils.apk.font.BundledFontScanner
import com.absinthe.libchecker.utils.dex.bufferedDexNames
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Collections
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class FeatureEntriesTest {
  @get:Rule val folder = TemporaryFolder()

  @Test
  fun readersShareOneEnumerationAndKeepNamedLookupsAndDexOrder() {
    val file = folder.newFile("features.apk")
    ZipOutputStream(file.outputStream()).use { out ->
      fun entry(name: String, contents: ByteArray = byteArrayOf()) {
        out.putNextEntry(ZipEntry(name))
        out.write(contents)
        out.closeEntry()
      }
      entry("res/drawable/logo.png")
      entry("assets/composeResources/")
      entry("assets/composeResources/drawable/image.png")
      entry("assets/composeResources/font/Book.TtF", ByteBuffer.allocate(12).putInt(0x10000).putShort(1).array())
      entry("META-INF/example.kotlin_module")
      entry("META-INF/androidx.compose.material_custom.version")
      entry("classes2.dex")
      entry("nested/classes3.dex")
      entry("classes.dex")
      entry("META-INF/com/android/build/gradle/app-metadata.properties", "androidGradlePluginVersion=9.1".toByteArray())
    }
    ZipFileCompat(file).use { zip ->
      var enumerations = 0
      val counted = object : IZipFile by zip {
        override fun getZipEntries() = zip.getZipEntries().also { enumerations++ }
      }
      val view = counted.featureEntries {}
      assertEquals(KotlinComposeEvidenceReader.readUsage(ZipBuildInput(zip)), KotlinComposeEvidenceReader.readUsage(ZipBuildInput(view)))
      assertTrue(ComposeResourceEvidence.hasPayload(ZipBuildInput(view)) {})
      assertEquals("9.1", ZipBuildInput(view).readAgpVersion().version)
      assertEquals("assets/composeResources/font/Book.TtF", BundledFontScanner("pkg", file.path, view) {}.entries.single().entryName)
      val expected = listOf("classes2.dex", "nested/classes3.dex", "classes.dex")
      assertEquals(expected, zip.bufferedDexNames {})
      assertEquals(expected, view.bufferedDexNames {})
      assertEquals(1, enumerations)
      view.close()
      assertEquals("9.1", ZipBuildInput(zip).readAgpVersion().version)
    }
  }

  @Test
  fun incompleteDirectoriesFallBackToOriginalReadersAndCancellationPropagates() {
    val zip = object : IZipFile {
      override fun getZipEntries() = Collections.enumeration(Collections.nCopies(5000, ZipEntry("classes.dex")))
      override fun getEntry(name: String): ZipEntry? = null
      override fun getInputStream(entry: ZipEntry) = error("No streams expected")
      override fun close() = Unit
    }
    assertSame(zip, zip.featureEntries {})
    val failing = object : IZipFile by zip {
      override fun getZipEntries() = throw IOException()
    }
    assertSame(failing, failing.featureEntries {})
    assertFailsWith<CancellationException> { zip.featureEntries { throw CancellationException() } }
  }
}
