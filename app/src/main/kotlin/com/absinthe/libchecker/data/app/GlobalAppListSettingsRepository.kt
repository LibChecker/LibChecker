package com.absinthe.libchecker.data.app

import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository
import com.absinthe.libchecker.domain.settings.repository.AppearanceSettingsRepository

class GlobalAppListSettingsRepository(private val appearance: AppearanceSettingsRepository) : AppListSettingsRepository {
  override val displayOptions: Int
    get() = DisplayPreferences.options.value

  override val itemDisplayOptions: Int
    get() = DisplayPreferences.itemOptions.value

  override val colorfulRuleIcon: Boolean
    get() = appearance.colorfulRuleIcon

  override val displayOptionsValues = DisplayPreferences.options.values
  override val itemDisplayOptionsValues = DisplayPreferences.itemOptions.values

  override fun setDisplayOptions(options: Int) {
    DisplayPreferences.options.value = options
  }

  override fun setItemDisplayOptions(options: Int) {
    DisplayPreferences.itemOptions.value = options
  }
}
