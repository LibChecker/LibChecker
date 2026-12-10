package com.absinthe.libchecker.data

import android.content.Context
import android.content.res.Configuration
import androidx.core.content.edit
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.constant.options.LibReferenceOptions
import com.absinthe.libchecker.constant.options.SnapshotOptions
import com.absinthe.libchecker.data.app.GlobalAppDetailSettingsRepository
import com.absinthe.libchecker.data.rules.GlobalRuleSettingsRepository
import com.absinthe.libchecker.data.settings.EncryptedGitHubCredentialsRepository
import com.absinthe.libchecker.data.settings.GlobalAppearanceSettingsRepository
import com.absinthe.libchecker.data.settings.GlobalDeveloperSettingsRepository
import com.absinthe.libchecker.data.settings.PrivacyPreferences
import com.absinthe.libchecker.data.snapshot.GlobalSnapshotSettingsRepository
import com.absinthe.libchecker.data.snapshot.LocalSnapshotBridgeAuthorization
import com.absinthe.libchecker.data.statistics.GlobalChartSettingsRepository
import com.absinthe.libchecker.data.statistics.GlobalLibReferenceSettingsRepository
import com.absinthe.libchecker.domain.app.detail.presentation.MODE_SORT_BY_SIZE
import com.absinthe.libchecker.domain.app.model.FileSizeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsRepositoriesInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext

  @Test
  fun appearanceReadsExistingKeysAndNotifiesActiveAndReturningCollectors() = runBlocking {
    val preferences = context.getSharedPreferences("appearance-repository-test", Context.MODE_PRIVATE)
    preferences.edit { clear() }
    try {
      val repository = GlobalAppearanceSettingsRepository(preferences)
      val defaults = repository.appearance
      assertEquals(Constants.DARK_MODE_FOLLOW_SYSTEM, defaults.darkMode)
      assertEquals(null, defaults.localeTag)
      assertFalse(defaults.isAmoledTheme || defaults.isBlurDesign || defaults.isFloatingNavBar)
      assertTrue(defaults.colorfulRuleIcon)
      assertTrue("Reading defaults must not persist them", preferences.all.isEmpty())

      withTimeout(5000) {
        val first = repository.appearanceValues.produceIn(this)
        val second = repository.appearanceValues.produceIn(this)
        assertEquals(defaults, first.receive())
        assertEquals(defaults, second.receive())
        repository.isBlurDesign = true
        val blurred = defaults.copy(isBlurDesign = true)
        assertEquals(blurred, first.receive())
        assertEquals(blurred, second.receive())
        assertTrue(preferences.getBoolean(Constants.PREF_BLUR_DESIGN, false))
        // Legacy preference widgets, imports and repository writes share one persisted source.
        preferences.edit {
          putString(Constants.PREF_DARK_MODE, Constants.DARK_MODE_ON)
          putString(Constants.PREF_LOCALE, "ja")
          putBoolean(Constants.PREF_AMOLED_THEME, true)
          putBoolean(Constants.PREF_FLOATING_NAV_BAR, true)
          putBoolean(Constants.PREF_COLORFUL_ICON, false)
        }
        val stored = blurred.copy(darkMode = Constants.DARK_MODE_ON, localeTag = "ja", isAmoledTheme = true, isFloatingNavBar = true, colorfulRuleIcon = false)
        assertEquals(stored, first.receive())
        assertEquals(stored, second.receive())
        first.cancel()
        second.cancel()
        // No active observer: synchronous reads and the next subscription must still be current.
        repository.isBlurDesign = false
        assertFalse(repository.isBlurDesign)
        assertEquals(stored.copy(isBlurDesign = false), repository.appearanceValues.first())
        assertEquals(repository.appearance, GlobalAppearanceSettingsRepository(preferences).appearance)
        preferences.edit { preferences.all.keys.forEach(::remove) }
        assertEquals(defaults, repository.appearanceValues.first())
      }
    } finally {
      preferences.edit { clear() }
    }
  }

  @Test
  fun ruleLanguageUsesPersistedNotificationsAndDoesNotSaveItsFallback() = runBlocking {
    val preferences = context.getSharedPreferences("rule-language-repository-test", Context.MODE_PRIVATE)
    preferences.edit { clear() }
    val locale = Locale.getDefault()
    try {
      Locale.setDefault(Locale.US)
      val repository = GlobalRuleSettingsRepository(preferences)
      assertEquals("en", repository.preferredRuleLanguage)
      assertTrue(preferences.all.isEmpty())
      withTimeout(5000) {
        val values = repository.ruleLanguage.produceIn(this)
        assertEquals("en", values.receive())
        repository.preferredRuleLanguage = "ja"
        assertEquals("ja", values.receive())
        assertEquals("ja", preferences.getString(Constants.PREF_RULE_LANGUAGE, null))
        preferences.edit { putString(Constants.PREF_RULE_LANGUAGE, "zh-Hans") }
        assertEquals("zh-Hans", values.receive())
        preferences.edit { remove(Constants.PREF_RULE_LANGUAGE) }
        assertEquals("en", values.receive())
        values.cancel()
        repository.preferredRuleLanguage = "zh_Hant"
        assertEquals("zh_Hant", GlobalRuleSettingsRepository(preferences).ruleLanguage.first())
      }
    } finally {
      Locale.setDefault(locale)
      preferences.edit { clear() }
    }
  }

  @Test
  fun existingPreferenceKeysRemainLiveAcrossRepositoryInstances() {
    val preferences = context.getSharedPreferences("remaining-settings-test", Context.MODE_PRIVATE)
    preferences.edit { clear() }
    try {
      val detail = GlobalAppDetailSettingsRepository(preferences)
      val snapshot = GlobalSnapshotSettingsRepository(preferences)
      val developer = GlobalDeveloperSettingsRepository(preferences)
      val charts = GlobalChartSettingsRepository(preferences)
      val appearance = GlobalAppearanceSettingsRepository(preferences)
      val references = GlobalLibReferenceSettingsRepository(appearance, preferences)
      assertEquals(MODE_SORT_BY_SIZE, detail.sortMode)
      assertFalse(detail.processMode || detail.longTapShareButtonTip || developer.debugMode || charts.isDetailedAbiChart)
      assertEquals(SnapshotOptions.DEFAULT_OPTIONS, snapshot.options)
      assertEquals(-1, snapshot.autoRemoveThreshold)
      assertEquals(Constants.SNAPSHOT_DEFAULT, snapshot.keepRule)
      assertEquals(LibReferenceOptions.DEFAULT_OPTIONS, references.options)
      assertFalse(references.pinchHintShown || references.treemapEnabled)
      assertTrue(PrivacyPreferences(preferences).anonymousAnalyticsEnabled)
      assertEquals(Constants.REPO_GITLAB, GlobalRuleSettingsRepository(preferences).remoteRepository)
      assertTrue(preferences.all.isEmpty())
      // Simulate an existing installation and preference-widget writes after repositories exist.
      preferences.edit {
        putInt(Constants.PREF_LIB_SORT_MODE, 2)
        putBoolean(Constants.PREF_PROCESS_MODE, true)
        putBoolean(Constants.PREF_LONG_TAP_SHARE_BUTTON_TIP, true)
        putBoolean(Constants.PREF_DEBUG_MODE, true)
        putBoolean(Constants.PREF_DETAILED_ABI_CHART, true)
        putInt(Constants.PREF_SNAPSHOT_OPTIONS, SnapshotOptions.USE_IEC_UNITS)
        putInt(Constants.PREF_SNAPSHOT_AUTO_REMOVE_THRESHOLD, 7)
        putString(Constants.PREF_SNAPSHOT_KEEP, Constants.SNAPSHOT_KEEP)
        putInt(Constants.PREF_LIB_REF_OPTIONS, 0)
        putBoolean(Constants.PREF_LIB_REF_PINCH_HINT_SHOWN, true)
        putBoolean(Constants.PREF_LIB_REF_TREEMAP, true)
        putBoolean(Constants.PREF_ANONYMOUS_ANALYTICS, false)
        putString(Constants.PREF_RULES_REPO, Constants.REPO_GITHUB)
      }
      assertEquals(2, detail.sortMode)
      assertTrue(detail.processMode && detail.longTapShareButtonTip && developer.debugMode && charts.isDetailedAbiChart)
      assertTrue(snapshot.listDisplayOptions.useIecUnits)
      assertEquals(7, snapshot.autoRemoveThreshold)
      assertEquals(Constants.SNAPSHOT_KEEP, snapshot.keepRule)
      assertEquals(0, references.options)
      assertTrue(references.pinchHintShown && references.treemapEnabled)
      assertFalse(PrivacyPreferences(preferences).anonymousAnalyticsEnabled)
      assertEquals(Constants.REPO_GITHUB, GlobalRuleSettingsRepository(preferences).remoteRepository)

      detail.setSortMode(MODE_SORT_BY_SIZE)
      detail.setProcessMode(false)
      detail.longTapShareButtonTip = false
      snapshot.options = SnapshotOptions.DEFAULT_OPTIONS
      snapshot.autoRemoveThreshold = 3
      snapshot.keepRule = Constants.SNAPSHOT_DISCARD
      snapshot.setLegacyDetail(true)
      developer.debugMode = false
      charts.isDetailedAbiChart = false
      references.options = LibReferenceOptions.DEFAULT_OPTIONS
      references.pinchHintShown = false
      references.treemapEnabled = false
      val restored = GlobalSnapshotSettingsRepository(preferences)
      assertEquals(snapshot.options, restored.options)
      assertEquals(3, restored.autoRemoveThreshold)
      assertEquals(Constants.SNAPSHOT_DISCARD, restored.keepRule)
      assertTrue(restored.legacyDetail)
      assertEquals(MODE_SORT_BY_SIZE, GlobalAppDetailSettingsRepository(preferences).sortMode)
      assertFalse(GlobalAppDetailSettingsRepository(preferences).processMode)
      assertFalse(GlobalAppDetailSettingsRepository(preferences).longTapShareButtonTip)
      assertFalse(GlobalDeveloperSettingsRepository(preferences).debugMode)
      assertFalse(GlobalChartSettingsRepository(preferences).isDetailedAbiChart)
      val restoredReferences = GlobalLibReferenceSettingsRepository(appearance, preferences)
      assertEquals(LibReferenceOptions.DEFAULT_OPTIONS, restoredReferences.options)
      assertFalse(restoredReferences.pinchHintShown || restoredReferences.treemapEnabled)
    } finally {
      preferences.edit { clear() }
    }
  }

  @Test
  fun credentialsPreserveMigrationVersionAndAuthorizationBoundaries() {
    val preferences = context.getSharedPreferences("github-credentials-test", Context.MODE_PRIVATE)
    preferences.edit {
      clear()
      putString(Constants.PREF_GITHUB_API_TOKEN, " legacy-test-token ")
      putInt(Constants.PREF_GITHUB_API_TOKEN_VERSION, 4)
    }
    var encrypted = ""
    var allowWrite = true
    val repository = EncryptedGitHubCredentialsRepository(preferences, { encrypted }) {
      if (allowWrite) encrypted = it
      allowWrite
    }
    try {
      assertEquals("legacy-test-token", repository.token)
      assertEquals("legacy-test-token", encrypted)
      assertFalse(preferences.contains(Constants.PREF_GITHUB_API_TOKEN))
      assertEquals(4, repository.version)
      repository.token = " legacy-test-token "
      assertEquals(4, repository.version)
      repository.token = " replacement-test-token "
      assertEquals(5, repository.version)
      assertEquals("Bearer replacement-test-token", repository.authorizationHeaderFor("https://api.github.com/repos/a/b"))
      assertEquals(null, repository.authorizationHeaderFor("https://api.github.com.example.org/repos/a/b"))
      assertEquals(null, repository.authorizationHeaderFor("http://api.github.com/repos/a/b"))
      assertEquals(null, repository.authorizationHeaderFor("https://raw.githubusercontent.com/a/b"))
      assertEquals("replacement-test-token", EncryptedGitHubCredentialsRepository(preferences, { encrypted }, { false }).token)
      allowWrite = false
      repository.token = "rejected-test-token"
      assertEquals("replacement-test-token", repository.token)
      assertEquals(5, repository.version)
      allowWrite = true
      repository.token = ""
      assertEquals(6, repository.version)
      assertEquals(null, repository.authorizationHeaderFor("https://api.github.com/"))
      // Preserve the previous fail-closed behavior when legacy encryption fails.
      preferences.edit { putString(Constants.PREF_GITHUB_API_TOKEN, "unmigratable-test-token") }
      allowWrite = false
      assertEquals("", repository.token)
      assertFalse(preferences.contains(Constants.PREF_GITHUB_API_TOKEN))
    } finally {
      preferences.edit { clear() }
    }
  }

  @Test
  fun bridgeAuthorizationKeepsExistingLinksAndSurvivesRecreation() {
    val preferences = context.getSharedPreferences("snapshot-bridge-test", Context.MODE_PRIVATE)
    preferences.edit {
      clear()
      putString(Constants.PREF_UUID, "existing-install-uuid")
    }
    try {
      val installedAt = 123456789L
      val expected = ("existing-install-uuid".hashCode() + installedAt).mod(90000) + 10000
      val authorization = LocalSnapshotBridgeAuthorization(preferences) { installedAt }
      assertEquals(expected, authorization.key())
      assertEquals(expected, LocalSnapshotBridgeAuthorization(preferences) { installedAt }.key())
      preferences.edit { remove(Constants.PREF_UUID) }
      val generated = authorization.key()
      assertTrue(generated in 10000..99999)
      assertTrue(preferences.getString(Constants.PREF_UUID, "").orEmpty().isNotBlank())
      assertEquals(generated, LocalSnapshotBridgeAuthorization(preferences) { installedAt }.key())
    } finally {
      preferences.edit { clear() }
    }
  }

  @Test
  fun existingSizeFormatterSeesUnitChangesWithoutRecreation() {
    val preferences = context.getSharedPreferences("file-size-format-test", Context.MODE_PRIVATE)
    preferences.edit { clear() }
    try {
      val settings = GlobalSnapshotSettingsRepository(preferences)
      val formatter = FileSizeFormatter(context, settings)
      val size = 12345678L
      settings.options = 0
      val decimal = formatter.format(context, size, showBytes = false)
      settings.options = SnapshotOptions.USE_IEC_UNITS
      val binary = formatter.format(context, size, showBytes = false)
      if (formatter.supportsIec) {
        assertTrue(decimal.isNotBlank() && binary.isNotBlank())
        assertNotEquals(decimal, binary)
      }
      assertEquals("$binary ($size Bytes)", formatter.format(context, size))
      val english = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.US) })
      val german = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.GERMANY) })
      val englishText = formatter.format(english, size, showBytes = false)
      val germanText = formatter.format(german, size, showBytes = false)
      assertNotEquals("Formatting must follow the page locale, not the application context", englishText, germanText)
    } finally {
      preferences.edit { clear() }
    }
  }
}
