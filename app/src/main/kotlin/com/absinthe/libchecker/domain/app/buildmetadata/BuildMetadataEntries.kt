package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.io.FilterInputStream
import java.io.InputStream
import java.util.Properties

internal val COMPOSE_VERSION_ENTRIES = arrayOf(
  "META-INF/androidx.compose.runtime_runtime.version",
  "META-INF/androidx.compose.ui_ui.version",
  "META-INF/androidx.compose.ui_ui-tooling-preview.version",
  "META-INF/androidx.compose.foundation_foundation.version",
  "META-INF/androidx.compose.animation_animation.version"
)

private val DATA_BINDING_VERSION_ENTRIES = arrayOf(
  "META-INF/androidx.databinding_viewbinding.version",
  "META-INF/androidx.databinding_databindingKtx.version",
  "META-INF/androidx.databinding_library.version"
)

internal data class ComponentVersion(val value: String, val entryName: String)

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

private const val AGP_CREATED_BY = "Created-By: Android Gradle "

// A fallback can prove AGP usage even when a higher-priority entry could not be read.
internal data class AgpVersionRead(val version: String?, val complete: Boolean)

internal fun IZipFile.readAgpVersion(checkCancelled: () -> Unit = {}): AgpVersionRead {
  var complete = true
  fun read(name: String, decode: (InputStream) -> String?): String? {
    checkCancelled()
    return runCatching {
      val entry = getEntry(name) ?: return null
      if (entry.isDirectory) return null
      getInputStream(entry).cancellable(checkCancelled).use(decode)?.takeIf { it.isNotBlank() }
    }.getOrElseRecoverable {
      complete = false
      null
    }
  }

  val version = read("META-INF/com/android/build/gradle/app-metadata.properties") { input ->
    Properties().apply { load(input) }.getProperty("androidGradlePluginVersion")
  } ?: read("META-INF/MANIFEST.MF") { input ->
    input.bufferedReader().lineSequence().firstNotNullOfOrNull { line ->
      checkCancelled()
      if (line.startsWith(AGP_CREATED_BY)) line.removePrefix(AGP_CREATED_BY).takeIf { it.isNotBlank() } else null
    }
  } ?: readComponentVersion(DATA_BINDING_VERSION_ENTRIES, checkCancelled) { complete = false }?.value
  checkCancelled()
  return AgpVersionRead(version, complete)
}

private fun InputStream.cancellable(checkCancelled: () -> Unit): InputStream = object : FilterInputStream(this) {
  override fun read(): Int {
    checkCancelled()
    return super.read()
  }

  override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
    checkCancelled()
    return `in`.read(buffer, offset, minOf(length, DEFAULT_BUFFER_SIZE))
  }
}
