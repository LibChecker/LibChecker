package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import java.io.ByteArrayInputStream
import java.util.Enumeration
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class AgpArchiveTest {
  @get:Rule
  val temporary = TemporaryFolder()

  @Test
  fun prefersBuildMetadataAndFallsBackToLegacyManifest() {
    val metadata = "META-INF/com/android/build/gradle/app-metadata.properties"
    val manifest = "META-INF/MANIFEST.MF"
    val legacy = manifest to "Manifest-Version: 1.0\r\nCreated-By: Android Gradle 4.2.2\r\n"
    val binding = "META-INF/androidx.databinding_viewbinding.version"
    val ktx = "META-INF/androidx.databinding_databindingKtx.version"
    val samples = listOf(
      mapOf(legacy, metadata to "androidGradlePluginVersion=9.0.0") to "9.0.0",
      mapOf(legacy) to "4.2.2",
      mapOf(legacy, metadata to "androidGradlePluginVersion= ", binding to "7.1") to "4.2.2",
      mapOf(manifest to "Created-By: Android Gradle   \r\n", binding to " \n", ktx to "7.2\n") to "7.2",
      mapOf(ktx to "7.2", binding to "7.1") to "7.1",
      mapOf(binding to " ", ktx to "") to null,
      mapOf(manifest to "Created-By: rustc 1.80", "assets/app-metadata.properties" to "androidGradlePluginVersion=9") to null
    )
    for ((entries, expected) in samples) {
      val archive = temporary.newFile()
      ZipOutputStream(archive.outputStream()).use { zip ->
        for ((name, contents) in entries) {
          zip.putNextEntry(ZipEntry(name))
          zip.write(contents.toByteArray())
        }
      }
      ZipFileCompat(archive).use { assertEquals(AgpVersionRead(expected, complete = true), ZipBuildInput(it).readAgpVersion(), message = entries.keys.toString()) }
    }
  }

  @Test
  fun cancellationStopsLongEntriesBeforeEofWithoutClosingTheBorrowedZip() {
    for (path in listOf("META-INF/com/android/build/gradle/app-metadata.properties", "META-INF/MANIFEST.MF")) {
      val bytes = ByteArray(64 * 1024) { 65 }
      val input = object : ByteArrayInputStream(bytes) {
        var closed = false
        override fun close() {
          closed = true
          super.close()
        }
      }
      val zip = object : IZipFile {
        override fun getZipEntries(): Enumeration<out ZipEntry> = throw AssertionError("No enumeration needed")
        override fun getEntry(name: String) = if (name == path) ZipEntry(name) else null
        override fun getInputStream(entry: ZipEntry) = input
        override fun close(): Unit = throw AssertionError("Caller owns the archive")
      }
      assertFailsWith<CancellationException> {
        ZipBuildInput(zip).readAgpVersion { if (input.available() != bytes.size) throw CancellationException() }
      }
      assertTrue(input.closed, message = path)
      assertTrue(input.available() > 0, message = path)
    }
  }
}
