package com.absinthe.libchecker.constant

import androidx.core.content.edit
import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.LibCheckerApp
import com.absinthe.libchecker.LibCheckerApp.Companion.app
import com.absinthe.libchecker.app.SystemServices
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.constant.options.LibReferenceOptions
import com.absinthe.libchecker.constant.options.SnapshotOptions
import com.absinthe.libchecker.domain.app.detail.presentation.MODE_SORT_BY_SIZE
import com.absinthe.libchecker.domain.rules.defaultRuleLanguage
import com.absinthe.libchecker.utils.GitHubTokenStore
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.SPDelegates
import com.absinthe.libchecker.utils.SPUtils
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber

const val SP_NAME = "${BuildConfig.APPLICATION_ID}_preferences"

object GlobalValues {

  fun generateAuthKey(): Int {
    if (uuid.isEmpty()) {
      uuid = UUID.randomUUID().toString()
    }
    return (uuid.hashCode() + PackageUtils.getPackageInfo(app.packageName).firstInstallTime).mod(90000) + 10000
  }

  val preferencesFlow = MutableSharedFlow<Pair<String, Any>>()

  var advancedOptions: Int by SPDelegates(Constants.PREF_ADVANCED_OPTIONS, AdvancedOptions.DEFAULT_OPTIONS)

  var itemAdvancedOptions: Int by SPDelegates(Constants.PREF_ITEM_ADVANCED_OPTIONS, AdvancedOptions.ITEM_DEFAULT_OPTIONS)

  var libReferencePinchHintShown: Boolean by SPDelegates(Constants.PREF_LIB_REF_PINCH_HINT_SHOWN, false)
  var libReferenceTreemap: Boolean by SPDelegates(Constants.PREF_LIB_REF_TREEMAP, false)
  var libReferenceOptions: Int by SPDelegates(Constants.PREF_LIB_REF_OPTIONS, LibReferenceOptions.DEFAULT_OPTIONS)

  var snapshotOptions: Int by SPDelegates(Constants.PREF_SNAPSHOT_OPTIONS, SnapshotOptions.DEFAULT_OPTIONS)

  var repo: String by SPDelegates(Constants.PREF_RULES_REPO, Constants.REPO_GITLAB)

  var snapshotTimestamp: Long by SPDelegates(Constants.PREF_SNAPSHOT_TIMESTAMP, 0)

  var distributionUpdateTimestamp: Long by SPDelegates(Constants.PREF_DISTRIBUTION_UPDATE_TIMESTAMP, 0)

  var debugMode: Boolean by SPDelegates(Constants.PREF_DEBUG_MODE, false)

  var snapshotKeep: String by SPDelegates(Constants.PREF_SNAPSHOT_KEEP, Constants.SNAPSHOT_DEFAULT)

  var darkMode: String by SPDelegates(Constants.PREF_DARK_MODE, Constants.DARK_MODE_FOLLOW_SYSTEM)

  var isAmoledTheme: Boolean by SPDelegates(Constants.PREF_AMOLED_THEME, false)

  var libSortMode: Int by SPDelegates(Constants.PREF_LIB_SORT_MODE, MODE_SORT_BY_SIZE)

  var processMode: Boolean by SPDelegates(Constants.PREF_PROCESS_MODE, false)

  var libReferenceThreshold: Int by SPDelegates(Constants.PREF_LIB_REF_THRESHOLD, 2)

  val isShowSystemApps: Boolean
    get() = (advancedOptions and AdvancedOptions.SHOW_SYSTEM_APPS) > 0

  var isColorfulIcon: Boolean by SPDelegates(Constants.PREF_COLORFUL_ICON, true)

  var isBlurDesign: Boolean by SPDelegates(Constants.PREF_BLUR_DESIGN, false)
  var isFloatingNavBar: Boolean by SPDelegates(Constants.PREF_FLOATING_NAV_BAR, false)

  val isAnonymousAnalyticsEnabled: Boolean by SPDelegates(Constants.PREF_ANONYMOUS_ANALYTICS, true)

  var isDetailedAbiChart: Boolean by SPDelegates(Constants.PREF_DETAILED_ABI_CHART, false)

  private var storedRuleLanguage: String by SPDelegates(Constants.PREF_RULE_LANGUAGE, "")
  private val ruleLanguageState by lazy { MutableStateFlow(preferredRuleLanguage) }
  val ruleLanguage get() = ruleLanguageState.asStateFlow()

  var preferredRuleLanguage: String
    get() = storedRuleLanguage.ifEmpty { defaultRuleLanguage(Locale.getDefault()) }
    set(value) {
      storedRuleLanguage = value
      ruleLanguageState.value = preferredRuleLanguage
    }

  var githubApiTokenVersion: Int by SPDelegates(Constants.PREF_GITHUB_API_TOKEN_VERSION, 0)

  var githubApiToken: String
    get() {
      val token = GitHubTokenStore.get()
      if (token.isNotEmpty()) {
        return token
      }

      val legacyToken = SPUtils.sp
        .getString(Constants.PREF_GITHUB_API_TOKEN, null)
        ?.trim()
        .orEmpty()
      if (legacyToken.isNotEmpty()) {
        if (GitHubTokenStore.set(legacyToken)) {
          SPUtils.sp.edit { remove(Constants.PREF_GITHUB_API_TOKEN) }
          return legacyToken
        }
        SPUtils.sp.edit { remove(Constants.PREF_GITHUB_API_TOKEN) }
        return String()
      }
      return String()
    }
    set(value) {
      val token = value.trim()
      if (token == githubApiToken) {
        SPUtils.sp.edit { remove(Constants.PREF_GITHUB_API_TOKEN) }
        return
      }

      SPUtils.sp.edit { remove(Constants.PREF_GITHUB_API_TOKEN) }
      if (GitHubTokenStore.set(token)) {
        githubApiTokenVersion += 1
      }
    }

  private const val GITHUB_API_ROOT_URL = "https://api.github.com/"

  private val githubApiAuthorizationHeader: String?
    get() = githubApiToken
      .trim()
      .takeIf { it.isNotEmpty() }
      ?.let { "Bearer $it" }

  fun githubApiAuthorizationHeaderFor(url: String): String? {
    return githubApiAuthorizationHeader.takeIf { url.startsWith(GITHUB_API_ROOT_URL) }
  }

  var locale: Locale = Locale.getDefault()
    get() {
      if (OsUtils.atLeastT()) {
        val locale = try {
          SystemServices.localeManager.getApplicationLocales(LibCheckerApp.app.packageName).get(0) ?: Locale.getDefault()
        } catch (e: SecurityException) {
          Timber.w(e, "Unable to read application locales")
          Locale.getDefault()
        }
        if (locale != field) {
          field = locale
          SPUtils.sp.edit { putString(Constants.PREF_LOCALE, locale.toLanguageTag()) }
        }
        return locale
      }
      val tag = SPUtils.sp.getString(Constants.PREF_LOCALE, null)
      if (tag.isNullOrEmpty() || "SYSTEM" == tag) {
        return Locale.getDefault()
      }
      return Locale.forLanguageTag(tag)
    }
    set(value) {
      field = value
      SPUtils.sp.edit { putString(Constants.PREF_LOCALE, value.toLanguageTag()) }
    }

  var uuid: String by SPDelegates(Constants.PREF_UUID, String())

  var isGitHubReachable = true

  var trackItemsChanged = false

  var snapshotAutoRemoveThreshold: Int by SPDelegates(Constants.PREF_SNAPSHOT_AUTO_REMOVE_THRESHOLD, -1)

  var longTapShareButtonTip: Boolean by SPDelegates(Constants.PREF_LONG_TAP_SHARE_BUTTON_TIP, false)
}
