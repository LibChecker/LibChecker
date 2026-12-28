package com.absinthe.libchecker.utils

import org.intellij.lang.annotations.Language

object JsonUtil {
  val json = persistedJson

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
