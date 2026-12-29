package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.requireBoundedJsonDepth
import io.github.libchecker.kapk.DexStringView
import io.github.libchecker.kapk.DexView
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

const val R8_MARKER_PREFIX = "~~R8{"

object R8BuildMetadataDetector {
  private const val MAX_MARKER_LENGTH = 16_384

  fun detect(
    zip: ApkBuildInput<*>,
    onReadFailure: () -> Unit = {},
    checkCancelled: () -> Unit = {}
  ): List<String> {
    val results = linkedSetOf<String>()
    val query: suspend (DexStringView) -> Unit = { strings -> results.addAll(detect(strings, onReadFailure, checkCancelled)) }
    zip.visitDex(null, query, checkCancelled, onReadFailure) { dex ->
      results.addAll(detect(dex.strings, onReadFailure, checkCancelled))
    }
    return results.toList()
  }

  suspend fun detect(
    dex: DexView,
    onReadFailure: () -> Unit = {},
    checkCancelled: () -> Unit = {}
  ): List<String> = detect(dex.strings, onReadFailure, checkCancelled)

  suspend fun detect(
    dex: DexStringView,
    onReadFailure: () -> Unit = {},
    checkCancelled: () -> Unit = {}
  ): List<String> {
    val results = linkedSetOf<String>()
    runCatching {
      checkCancelled()
      for (marker in dex.stringsWithPrefix(R8_MARKER_PREFIX, MAX_MARKER_LENGTH).getOrThrow()) {
        checkCancelled()
        parseMarker(marker)?.let(results::add)
      }
    }.getOrElseRecoverable { e ->
      onReadFailure()
    }
    return results.toList()
  }

  fun parseMarker(string: String): String? {
    if (!string.startsWith(R8_MARKER_PREFIX) || string.length > MAX_MARKER_LENGTH) return null
    return runCatching {
      val text = string.substring(4)
      requireBoundedJsonDepth(text)
      val fields = kotlinx.serialization.json.Json.parseToJsonElement(text).jsonObject
      fun stringField(key: String) = (fields[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
      val version = stringField("version")?.takeIf {
        it.length <= 128 && it.matches(Regex("[0-9][A-Za-z0-9._+\\-]*"))
      } ?: return null
      when (stringField("r8-mode")) {
        "full" -> "$version (Full)"
        "compatibility" -> "$version (Compatibility)"
        else -> version
      }
    }.getOrElse { failure ->
      if (failure !is Exception) throw failure
      null
    }
  }
}
