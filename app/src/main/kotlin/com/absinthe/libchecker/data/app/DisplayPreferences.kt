package com.absinthe.libchecker.data.app

import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.utils.SPUtils
import com.absinthe.libchecker.utils.observeValues
import kotlinx.coroutines.flow.Flow

internal object DisplayPreferences {
  val options = Preference(Constants.PREF_ADVANCED_OPTIONS, AdvancedOptions.DEFAULT_OPTIONS)
  val itemOptions = Preference(Constants.PREF_ITEM_ADVANCED_OPTIONS, AdvancedOptions.ITEM_DEFAULT_OPTIONS)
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
    val values: Flow<T> = SPUtils.sp.observeValues(key) { value }
  }
}
