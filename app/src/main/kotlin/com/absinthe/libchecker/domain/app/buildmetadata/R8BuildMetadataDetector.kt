package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.utils.JsonUtil
import com.absinthe.libchecker.utils.dex.StoredDexQuery
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import io.github.libchecker.kapk.DexStringView
import io.github.libchecker.kapk.DexView
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

internal object R8BuildMetadataDetector {
  private const val MAX_MARKER_LENGTH = 16_384

  fun detect(
    zip: IZipFile,
    onReadFailure: () -> Unit = {},
    checkCancelled: () -> Unit = {}
  ): List<String> {
    val results = linkedSetOf<String>()
    val query = StoredDexQuery(null) { strings -> results.addAll(detect(strings, onReadFailure, checkCancelled)) }
    visitBuildMetadataDexFiles(zip, checkCancelled, onReadFailure, query) { dex ->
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

  internal fun parseMarker(string: String): String? {
    if (!string.startsWith(R8_MARKER_PREFIX) || string.length > MAX_MARKER_LENGTH) return null
    return runCatching {
      val text = string.substring(4)
      JsonUtil.requireBoundedDepth(text)
      val fields = JsonUtil.json.parseToJsonElement(text).jsonObject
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
