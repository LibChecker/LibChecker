package com.absinthe.libchecker.utils

// Bound recursive decoding before constructing models. The JSON decoder
// still validates syntax, including matching delimiters and escapes.
fun requireBoundedJsonDepth(text: String) {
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
