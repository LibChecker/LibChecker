package com.absinthe.libchecker.data.settings

import android.content.SharedPreferences
import androidx.core.content.edit
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.settings.repository.AppearanceSettings
import com.absinthe.libchecker.domain.settings.repository.AppearanceSettingsRepository
import com.absinthe.libchecker.utils.SPUtils
import com.absinthe.libchecker.utils.observeValues

class GlobalAppearanceSettingsRepository(
  private val preferences: SharedPreferences = SPUtils.sp
) : AppearanceSettingsRepository {
  override var darkMode: String
    get() = preferences.getString(Constants.PREF_DARK_MODE, Constants.DARK_MODE_FOLLOW_SYSTEM).orEmpty()
    set(value) {
      preferences.edit { putString(Constants.PREF_DARK_MODE, value) }
    }

  override var localeTag: String?
    get() = preferences.getString(Constants.PREF_LOCALE, null)
    set(value) {
      preferences.edit { putString(Constants.PREF_LOCALE, value) }
    }

  override var isAmoledTheme: Boolean
    get() = preferences.getBoolean(Constants.PREF_AMOLED_THEME, false)
    set(value) {
      preferences.edit { putBoolean(Constants.PREF_AMOLED_THEME, value) }
    }

  override var isBlurDesign: Boolean
    get() = preferences.getBoolean(Constants.PREF_BLUR_DESIGN, false)
    set(value) {
      preferences.edit { putBoolean(Constants.PREF_BLUR_DESIGN, value) }
    }

  override var isFloatingNavBar: Boolean
    get() = preferences.getBoolean(Constants.PREF_FLOATING_NAV_BAR, false)
    set(value) {
      preferences.edit { putBoolean(Constants.PREF_FLOATING_NAV_BAR, value) }
    }

  override var colorfulRuleIcon: Boolean
    get() = preferences.getBoolean(Constants.PREF_COLORFUL_ICON, true)
    set(value) {
      preferences.edit { putBoolean(Constants.PREF_COLORFUL_ICON, value) }
    }

  override val appearance: AppearanceSettings
    get() = AppearanceSettings(darkMode, localeTag, isAmoledTheme, isBlurDesign, isFloatingNavBar, colorfulRuleIcon)

  override val appearanceValues = preferences.observeValues(
    Constants.PREF_DARK_MODE,
    Constants.PREF_LOCALE,
    Constants.PREF_AMOLED_THEME,
    Constants.PREF_BLUR_DESIGN,
    Constants.PREF_FLOATING_NAV_BAR,
    Constants.PREF_COLORFUL_ICON
  ) { appearance }
}
