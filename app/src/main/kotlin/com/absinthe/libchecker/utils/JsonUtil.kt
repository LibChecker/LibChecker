package com.absinthe.libchecker.utils

import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import org.intellij.lang.annotations.Language

object JsonUtil {
  @PublishedApi
  internal val moshi: Moshi = Moshi.Builder().build()

  inline fun <reified T> fromJson(@Language("JSON") string: String): T? = runCatching {
    moshi.adapter(T::class.java).fromJson(string)
  }.getOrElse { e ->
    if (e !is Exception) throw e
    e.printStackTrace()
    null
  }

  fun <T> fromJson(
    @Language("JSON") string: String,
    rawType: Class<*>,
    vararg typeArguments: Class<*>
  ): T? = runCatching {
    moshi.adapter<T>(Types.newParameterizedType(rawType, *typeArguments)).fromJson(string)
  }.getOrElse { e ->
    if (e !is Exception) throw e
    e.printStackTrace()
    null
  }

  @Language("JSON")
  inline fun <reified T> toJson(value: T?): String? = runCatching {
    moshi.adapter(T::class.java).toJson(value)
  }.getOrElse { e ->
    if (e !is Exception) throw e
    e.printStackTrace()
    null
  }
}

inline fun <reified T> String.fromJson(): T? = JsonUtil.fromJson(this)

fun <T> String.fromJson(rawType: Class<*>, vararg typeArguments: Class<*>): T? = JsonUtil.fromJson(this, rawType, *typeArguments)

@Language("JSON")
fun Any?.toJson(): String? = JsonUtil.toJson(this)
