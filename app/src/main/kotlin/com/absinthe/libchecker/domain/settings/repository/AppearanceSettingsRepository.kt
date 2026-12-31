package com.absinthe.libchecker.domain.settings.repository

import kotlinx.coroutines.flow.Flow

interface AppearanceSettingsRepository {
  var darkMode: String
  var localeTag: String?
  var isAmoledTheme: Boolean
  var isBlurDesign: Boolean
  var isFloatingNavBar: Boolean
  var colorfulRuleIcon: Boolean
  val appearance: AppearanceSettings
  val appearanceValues: Flow<AppearanceSettings>
}

data class AppearanceSettings(
  val darkMode: String,
  val localeTag: String?,
  val isAmoledTheme: Boolean,
  val isBlurDesign: Boolean,
  val isFloatingNavBar: Boolean,
  val colorfulRuleIcon: Boolean
)
