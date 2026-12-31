package com.absinthe.libchecker.domain.settings.ui

import android.os.Bundle
import android.text.Html
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.ListPreference
import androidx.preference.PreferenceDataStore
import androidx.preference.TwoStatePreference
import com.absinthe.libchecker.R
import com.absinthe.libchecker.compat.currentAppLocale
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.settings.appearance.NightModeResolver
import com.absinthe.libchecker.domain.settings.model.LocalePreferenceSummary
import com.absinthe.libchecker.domain.settings.model.buildLocalePreferenceData
import com.absinthe.libchecker.ui.base.ThemeTransitionController
import com.absinthe.libchecker.utils.OsUtils
import java.util.Locale
import kotlinx.coroutines.launch
import timber.log.Timber

class AppearanceSettingsFragment : BaseSettingsFragment() {
  override val preferencesResource = R.xml.settings_appearance

  private val appearanceStore = object : PreferenceDataStore() {
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = with(settingsViewModel.appearance) {
      when (key) {
        Constants.PREF_AMOLED_THEME -> isAmoledTheme
        Constants.PREF_BLUR_DESIGN -> isBlurDesign
        Constants.PREF_FLOATING_NAV_BAR -> isFloatingNavBar
        Constants.PREF_COLORFUL_ICON -> colorfulRuleIcon
        Constants.PREF_LEGACY_SNAPSHOT_DETAIL -> settingsViewModel.legacySnapshotDetail
        else -> error("Unknown appearance toggle: $key")
      }
    }

    override fun putBoolean(key: String?, value: Boolean) {
      when (key) {
        Constants.PREF_AMOLED_THEME -> settingsViewModel.setAmoledTheme(value)
        Constants.PREF_BLUR_DESIGN -> settingsViewModel.setBlurDesign(value)
        Constants.PREF_FLOATING_NAV_BAR -> settingsViewModel.setFloatingNavBar(value)
        Constants.PREF_COLORFUL_ICON -> settingsViewModel.setColorfulRuleIcon(value)
        Constants.PREF_LEGACY_SNAPSHOT_DETAIL -> settingsViewModel.setLegacySnapshotDetail(value)
        else -> error("Unknown appearance toggle: $key")
      }
    }

    override fun getString(key: String?, defValue: String?): String? = when (key) {
      Constants.PREF_DARK_MODE -> settingsViewModel.appearance.darkMode
      Constants.PREF_LOCALE -> settingsViewModel.appearance.localeTag ?: defValue
      else -> error("Unknown appearance choice: $key")
    }

    override fun putString(key: String?, value: String?) {
      when (key) {
        Constants.PREF_DARK_MODE -> settingsViewModel.selectDarkMode(requireNotNull(value))
        Constants.PREF_LOCALE -> settingsViewModel.selectLocale(requireNotNull(value))
        else -> error("Unknown appearance choice: $key")
      }
    }
  }

  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    // Set the store before inflation so even default initialization goes through the repositories.
    preferenceManager.preferenceDataStore = appearanceStore
    super.onCreatePreferences(savedInstanceState, rootKey)
    for (key in TOGGLE_KEYS) {
      findPreference<TwoStatePreference>(key)?.apply {
        isChecked = appearanceStore.getBoolean(key, false)
        setOnPreferenceChangeListener { _, newValue ->
          recordPreferenceEvent(key, newValue)
          true
        }
      }
    }
    for (key in listOf(Constants.PREF_DARK_MODE, Constants.PREF_LOCALE)) {
      findPreference<ListPreference>(key)?.apply {
        value = appearanceStore.getString(key, value)
      }
    }
    findPreference<TwoStatePreference>(Constants.PREF_BLUR_DESIGN)?.isVisible = OsUtils.atLeastT()
    val languagePreference =
      findPreference<ListPreference>(Constants.PREF_LOCALE)?.apply {
        isVisible = !OsUtils.atLeastT()
        setOnPreferenceChangeListener { _, newValue ->
          if (newValue is String) {
            settingsViewModel.selectLocale(newValue)
            Timber.d("Locale = $newValue")
            activity?.recreate()
          }
          true
        }
      }
    findPreference<ListPreference>(Constants.PREF_DARK_MODE)?.apply {
      summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
      setIcon(darkModePreferenceIconRes(value))
      setOnPreferenceChangeListener { _, newValue ->
        val selectedValue = newValue.toString()
        settingsViewModel.selectDarkMode(selectedValue)
        val nightMode = NightModeResolver.resolve(selectedValue)
        val applyPreferencePresentation = {
          value = selectedValue
          setIcon(darkModePreferenceIconRes(selectedValue))
        }
        val hostActivity = activity
        if (hostActivity is AppCompatActivity) {
          ThemeTransitionController.applyNightMode(
            activity = hostActivity,
            nightMode = nightMode,
            onWindowHidden = applyPreferencePresentation
          )
        } else {
          applyPreferencePresentation()
          AppCompatDelegate.setDefaultNightMode(nightMode)
        }
        true
      }
    }
    bindInlinePreferenceClickListeners()
    languagePreference?.let(::bindLocalePreference)
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    viewLifecycleOwner.lifecycleScope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
        settingsViewModel.appearanceValues.collect {
          for (key in TOGGLE_KEYS) {
            findPreference<TwoStatePreference>(key)?.isChecked = appearanceStore.getBoolean(key, false)
          }
        }
      }
    }
  }

  private companion object {
    val TOGGLE_KEYS = listOf(
      Constants.PREF_AMOLED_THEME,
      Constants.PREF_BLUR_DESIGN,
      Constants.PREF_FLOATING_NAV_BAR,
      Constants.PREF_COLORFUL_ICON,
      Constants.PREF_LEGACY_SNAPSHOT_DETAIL
    )
  }

  private fun bindLocalePreference(languagePreference: ListPreference) {
    if (!languagePreference.isVisible) return
    val tag = languagePreference.value
    val userLocale = currentAppLocale(settingsViewModel.appearance.localeTag)
    val displayData = buildLocalePreferenceData(
      entries = languagePreference.entries.toList(),
      entryValues = languagePreference.entryValues.toList(),
      selectedTag = tag
    ) { languageTag ->
      val locale = Locale.forLanguageTag(languageTag)
      locale.displayNameFor(locale) to locale.displayNameFor(userLocale)
    }
    Timber.d(
      "Locale = $tag, index = ${languagePreference.entryValues.indexOf(tag)}, " +
        "entries = ${languagePreference.entryValues.toList()}"
    )
    displayData.entries.forEach { entry ->
      languagePreference.entries[entry.index] = if (entry.selected) {
        entry.label
      } else {
        Html.fromHtml(entry.label, Html.FROM_HTML_MODE_LEGACY)
      }
    }
    when (val summary = displayData.summary) {
      LocalePreferenceSummary.FollowSystem -> {
        languagePreference.summary = getString(R.string.array_dark_mode_system)
      }

      is LocalePreferenceSummary.LocaleName -> {
        languagePreference.summary = summary.name
      }

      LocalePreferenceSummary.Unchanged -> Unit
    }
  }
}

private fun Locale.displayNameFor(displayLocale: Locale): String = if (script.isNotEmpty()) getDisplayScript(displayLocale) else getDisplayName(displayLocale)
