package com.absinthe.libchecker.compat

import com.absinthe.libchecker.LibCheckerApp
import com.absinthe.libchecker.app.SystemServices
import com.absinthe.libchecker.domain.settings.repository.AppearanceSettingsRepository
import com.absinthe.libchecker.utils.OsUtils
import java.util.Locale
import timber.log.Timber

internal val AppearanceSettingsRepository.currentLocale: Locale
  get() = currentAppLocale(localeTag)

internal fun currentAppLocale(tag: String?): Locale {
  if (OsUtils.atLeastT()) {
    return runCatching {
      val locales = SystemServices.localeManager.getApplicationLocales(LibCheckerApp.app.packageName)
      if (locales.isEmpty) Locale.getDefault() else locales[0]
    }.getOrElse { e ->
      if (e !is SecurityException) throw e
      Timber.w(e, "Unable to read application locales")
      Locale.getDefault()
    }
  }
  return if (tag.isNullOrEmpty() || tag == "SYSTEM") Locale.getDefault() else Locale.forLanguageTag(tag)
}
