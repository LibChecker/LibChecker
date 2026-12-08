package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.compat.ZipFileCompat
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AgpArchiveTest {
  @get:Rule
  val temporary = TemporaryFolder()

  @Test
  fun prefersBuildMetadataAndFallsBackToLegacyManifest() {
    val metadata = "META-INF/com/android/build/gradle/app-metadata.properties"
    val manifest = "META-INF/MANIFEST.MF"
    val legacy = manifest to "Manifest-Version: 1.0\r\nCreated-By: Android Gradle 4.2.2\r\n"
    val samples = listOf(
      mapOf(legacy, metadata to "androidGradlePluginVersion=9.0.0") to "9.0.0",
      mapOf(legacy) to "4.2.2",
      mapOf(legacy, metadata to "androidGradlePluginVersion= ") to "4.2.2",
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
      ZipFileCompat(archive).use { assertEquals(entries.keys.toString(), expected, it.readAgpVersion()) }
    }
  }
}
