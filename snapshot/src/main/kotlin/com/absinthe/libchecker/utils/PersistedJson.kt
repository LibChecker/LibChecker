package com.absinthe.libchecker.utils

import kotlinx.serialization.json.Json

// Persisted JSON keeps default values, omits nulls and accepts additive fields.
val persistedJson = Json {
  ignoreUnknownKeys = true
  encodeDefaults = true
  explicitNulls = false
}

// Some snapshot fields are compared as text. The previous UTF-8 writer escaped
// JS line separators and replaced unpaired surrogates with a question mark.
fun String.legacyJsonText(): String {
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
