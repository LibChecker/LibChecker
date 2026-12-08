package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.io.InputStreamReader
import java.util.Properties
import java.util.concurrent.CancellationException

internal val COMPOSE_VERSION_ENTRIES = arrayOf(
  "META-INF/androidx.compose.runtime_runtime.version",
  "META-INF/androidx.compose.ui_ui.version",
  "META-INF/androidx.compose.ui_ui-tooling-preview.version",
  "META-INF/androidx.compose.foundation_foundation.version",
  "META-INF/androidx.compose.animation_animation.version"
)

internal val DATA_BINDING_VERSION_ENTRIES = arrayOf(
  "META-INF/androidx.databinding_viewbinding.version",
  "META-INF/androidx.databinding_databindingKtx.version",
  "META-INF/androidx.databinding_library.version"
)

internal data class ComponentVersion(val value: String, val entryName: String)

internal fun IZipFile.readFirstPresentLine(entries: Array<String>): String? = readComponentVersion(entries)?.value

internal fun IZipFile.readComponentVersion(
  entries: Array<String>,
  checkCancelled: () -> Unit = {},
  onReadFailure: () -> Unit = {}
): ComponentVersion? {
  for (name in entries) {
    checkCancelled()
    runCatching {
      val entry = getEntry(name) ?: continue
      if (entry.isDirectory) continue
      val line = getInputStream(entry).bufferedReader(Charsets.UTF_8).use { reader ->
        val value = StringBuilder()
        while (true) {
          if (value.length % 256 == 0) checkCancelled()
          val next = reader.read()
          if (next == -1 || next == 10 || next == 13) break
          require(value.length < 4096) { "Oversized component version" }
          value.append(next.toChar())
        }
        value.toString()
      }
      checkCancelled()
      if (line.isNotBlank()) return ComponentVersion(line, name)
    }.getOrElseRecoverable { e ->
      onReadFailure()
    }
  }
  return null
}

internal fun ZipFileCompat.readAgpVersion(): String? {
  getEntry("META-INF/com/android/build/gradle/app-metadata.properties")?.let { entry ->
    runCatching {
      val properties = Properties()
      getInputStream(entry).use { properties.load(it) }
      properties.getProperty("androidGradlePluginVersion")?.takeIf { it.isNotBlank() }
    }.onFailure { if (it is CancellationException) throw it }.getOrNull()?.let { return it }
  }

  getEntry("META-INF/MANIFEST.MF")?.let { entry ->
    runCatching {
      InputStreamReader(getInputStream(entry), Charsets.UTF_8).buffered().useLines { lines ->
        lines.firstOrNull { it.startsWith("Created-By: Android Gradle ") }
          ?.removePrefix("Created-By: Android Gradle ")
          ?.takeIf { it.isNotBlank() }
      }
    }.onFailure { if (it is CancellationException) throw it }.getOrNull()?.let { return it }
  }

  return readFirstPresentLine(DATA_BINDING_VERSION_ENTRIES)
}
