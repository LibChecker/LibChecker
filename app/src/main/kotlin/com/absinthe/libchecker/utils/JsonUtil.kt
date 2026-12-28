package com.absinthe.libchecker.utils

import kotlinx.serialization.json.Json
import org.intellij.lang.annotations.Language

object JsonUtil {
  // Preserve persisted defaults and omitted nulls, and allow additive server fields.
  val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
  }

  // Bound recursive decoding before constructing models. The JSON decoder
  // still validates syntax, including matching delimiters and escapes.
  internal fun requireBoundedDepth(text: String) {
    var depth = 0
    var quoted = false
    var escaped = false
    for (c in text) {
      if (quoted) {
        if (!escaped && c == '"') quoted = false
        escaped = !escaped && c == '\\'
      } else {
        when (c) {
          '"' -> quoted = true
          '[', '{' -> require(++depth <= 64) { "JSON nesting exceeds limit" }
          ']', '}' -> require(--depth >= 0) { "Unexpected closing delimiter" }
        }
      }
    }
  }

  inline fun <reified T> fromJson(@Language("JSON") string: String): T? = try {
    json.decodeFromString<T>(string)
  } catch (_: IllegalArgumentException) {
    null
  }

  inline fun <reified T> toJson(value: T): String? = try {
    json.encodeToString(value).legacyJsonText()
  } catch (_: IllegalArgumentException) {
    null
  }
}

inline fun <reified T> String.fromJson(): T? = JsonUtil.fromJson(this)

@Language("JSON")
inline fun <reified T> T.toJson(): String? = JsonUtil.toJson(this)

// Some snapshot fields are compared as text. The previous UTF-8 writer escaped
// JS line separators and replaced unpaired surrogates with a question mark.
@PublishedApi
internal fun String.legacyJsonText(): String {
  val first = indexOfFirst { it == '\u2028' || it == '\u2029' || it.isSurrogate() }
  if (first < 0) return this
  return buildString(length) {
    append(this@legacyJsonText, 0, first)
    var i = first
    while (i < this@legacyJsonText.length) {
      val c = this@legacyJsonText[i++]
      when {
        c == '\u2028' -> append("\\u2028")

        c == '\u2029' -> append("\\u2029")

        c.isHighSurrogate() && this@legacyJsonText.getOrNull(i)?.isLowSurrogate() == true ->
          append(c).append(this@legacyJsonText[i++])

        c.isSurrogate() -> append('?')

        else -> append(c)
      }
    }
  }
}
