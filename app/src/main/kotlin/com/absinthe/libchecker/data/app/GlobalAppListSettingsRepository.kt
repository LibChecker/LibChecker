package com.absinthe.libchecker.data.app

import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository

class GlobalAppListSettingsRepository : AppListSettingsRepository {
  override val displayOptions: Int
    get() = DisplayPreferences.options.value

  override val itemDisplayOptions: Int
    get() = DisplayPreferences.itemOptions.value

  override val colorfulRuleIcon: Boolean
    get() = DisplayPreferences.colorfulIcon.value

  override val displayOptionsValues = DisplayPreferences.options.values
  override val itemDisplayOptionsValues = DisplayPreferences.itemOptions.values

  override fun setDisplayOptions(options: Int) {
    DisplayPreferences.options.value = options
  }

  override fun setItemDisplayOptions(options: Int) {
    DisplayPreferences.itemOptions.value = options
  }
}
