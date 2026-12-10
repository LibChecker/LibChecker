package com.absinthe.libchecker.utils

import android.content.Context
import android.content.SharedPreferences
import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.LibCheckerApp

object SPUtils {
  private const val SP_NAME = "${BuildConfig.APPLICATION_ID}_preferences"

  val sp: SharedPreferences by lazy {
    LibCheckerApp.app.getSharedPreferences(SP_NAME, Context.MODE_PRIVATE)
  }

  fun <T> getValue(name: String, default: T, preferences: SharedPreferences = sp): T = with(preferences) {
    val res: Any = when (default) {
      is Long -> getLong(name, default)
      is String -> getString(name, default).orEmpty()
      is Int -> getInt(name, default)
      is Boolean -> getBoolean(name, default)
      is Float -> getFloat(name, default)
      else -> throw java.lang.IllegalArgumentException()
    }
    @Suppress("UNCHECKED_CAST")
    res as T
  }

  fun <T> putValue(name: String, value: T, preferences: SharedPreferences = sp) = with(preferences.edit()) {
    when (value) {
      is Long -> putLong(name, value)
      is String -> putString(name, value)
      is Int -> putInt(name, value)
      is Boolean -> putBoolean(name, value)
      is Float -> putFloat(name, value)
      else -> throw IllegalArgumentException("This type can't be saved into Preferences")
    }.apply()
  }
}
