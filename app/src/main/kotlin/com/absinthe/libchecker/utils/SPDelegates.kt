package com.absinthe.libchecker.utils

import android.content.SharedPreferences
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

class SPDelegates<T>(private val key: String, private val default: T, private val preferences: SharedPreferences = SPUtils.sp) : ReadWriteProperty<Any?, T> {
  override fun getValue(thisRef: Any?, property: KProperty<*>): T {
    return SPUtils.getValue(key, default, preferences)
  }

  override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) {
    SPUtils.putValue(key, value, preferences)
  }
}
