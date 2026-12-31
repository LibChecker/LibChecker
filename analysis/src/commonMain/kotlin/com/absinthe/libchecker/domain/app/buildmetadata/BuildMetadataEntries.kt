package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable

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

data class ComponentVersion(val value: String, val entryName: String)

fun <E : Any> ApkBuildInput<E>.readComponentVersion(
  entries: Array<String>,
  checkCancelled: () -> Unit = {},
  onReadFailure: () -> Unit = {}
): ComponentVersion? {
  for (name in entries) {
    checkCancelled()
    runCatching {
      val entry = find(name) ?: continue
      if (isDirectory(entry)) continue
      val line = firstLine(entry, 4096, checkCancelled)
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
data class AgpVersionRead(val version: String?, val complete: Boolean)

fun <E : Any> ApkBuildInput<E>.readAgpVersion(checkCancelled: () -> Unit = {}): AgpVersionRead {
  var complete = true
  fun read(name: String, decode: (E) -> String?): String? {
    checkCancelled()
    return runCatching {
      val entry = find(name) ?: return null
      if (isDirectory(entry)) return null
      decode(entry)?.takeIf { it.isNotBlank() }
    }.getOrElseRecoverable {
      complete = false
      null
    }
  }

  val version = read("META-INF/com/android/build/gradle/app-metadata.properties") { entry ->
    property(entry, "androidGradlePluginVersion", checkCancelled)
  } ?: read("META-INF/MANIFEST.MF") { entry ->
    firstValue(entry, AGP_CREATED_BY, checkCancelled)
  } ?: readComponentVersion(DATA_BINDING_VERSION_ENTRIES, checkCancelled) { complete = false }?.value
  checkCancelled()
  return AgpVersionRead(version, complete)
}
