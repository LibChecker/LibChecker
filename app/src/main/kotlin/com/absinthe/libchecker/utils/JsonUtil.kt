package com.absinthe.libchecker.utils

import org.intellij.lang.annotations.Language

object JsonUtil {
  val json = persistedJson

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
