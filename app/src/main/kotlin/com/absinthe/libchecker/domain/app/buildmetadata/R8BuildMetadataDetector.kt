package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.utils.dex.readBoundedString
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.squareup.moshi.Moshi
import java.io.File

internal object R8BuildMetadataDetector {
  private const val MAX_MARKER_LENGTH = 16_384
  private val adapter = Moshi.Builder().build().adapter(Map::class.java)

  fun detect(
    apk: File,
    zip: IZipFile,
    onReadFailure: () -> Unit = {},
    checkCancelled: () -> Unit = {}
  ): List<String> {
    val results = linkedSetOf<String>()
    visitBuildMetadataDexFiles(apk, zip, readKotlin = false, readR8 = true, checkCancelled, onReadFailure) { dex ->
      results.addAll(detect(dex, onReadFailure, checkCancelled))
    }
    return results.toList()
  }

  fun detect(
    dex: DexBackedDexFile,
    onReadFailure: () -> Unit = {},
    checkCancelled: () -> Unit = {}
  ): List<String> {
    val results = linkedSetOf<String>()
    runCatching {
      val strings = dex.stringSection
      var low = 0
      var high = strings.size
      while (low < high) {
        checkCancelled()
        val middle = low + (high - low) / 2
        if (dex.readBoundedString(middle, R8_MARKER_PREFIX.length, prefixOnly = true)!! < R8_MARKER_PREFIX) low = middle + 1 else high = middle
      }
      while (low < strings.size) {
        checkCancelled()
        if (dex.readBoundedString(low, R8_MARKER_PREFIX.length, prefixOnly = true) != R8_MARKER_PREFIX) break
        dex.readBoundedString(low++, MAX_MARKER_LENGTH)?.let(::parseMarker)?.let(results::add)
      }
    }.getOrElseRecoverable { e ->
      onReadFailure()
    }
    return results.toList()
  }

  internal fun parseMarker(string: String): String? {
    if (!string.startsWith(R8_MARKER_PREFIX) || string.length > MAX_MARKER_LENGTH) return null
    return runCatching {
      val fields = adapter.fromJson(string.substring(4)) ?: return null
      val version = (fields["version"] as? String)?.takeIf {
        it.length <= 128 && it.matches(Regex("[0-9][A-Za-z0-9._+\\-]*"))
      } ?: return null
      when (fields["r8-mode"]) {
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
