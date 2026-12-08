package com.absinthe.libchecker.data.app

import android.content.SharedPreferences
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.utils.SPUtils
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

internal object DisplayPreferences {
  val options = Preference(Constants.PREF_ADVANCED_OPTIONS, AdvancedOptions.DEFAULT_OPTIONS)
  val itemOptions = Preference(Constants.PREF_ITEM_ADVANCED_OPTIONS, AdvancedOptions.ITEM_DEFAULT_OPTIONS)
  val colorfulIcon = Preference(Constants.PREF_COLORFUL_ICON, true)
  val threshold = Preference(Constants.PREF_LIB_REF_THRESHOLD, 2)

  val showSystemApps: Boolean
    get() = options.value and AdvancedOptions.SHOW_SYSTEM_APPS != 0

  class Preference<T>(private val key: String, private val default: T) {
    var value: T
      get() = SPUtils.getValue(key, default)
      set(value) {
        SPUtils.putValue(key, value)
      }

    // Observe the persisted source so preference widgets and repository writes share one path.
    val values: Flow<T> = callbackFlow {
      val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
        if (changed == null || changed == key) trySend(Unit)
      }
      SPUtils.sp.registerOnSharedPreferenceChangeListener(listener)
      trySend(Unit)
      awaitClose { SPUtils.sp.unregisterOnSharedPreferenceChangeListener(listener) }
    }.conflate().map { value }.distinctUntilChanged()
  }
}
