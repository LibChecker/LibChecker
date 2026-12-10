package com.absinthe.libchecker.data.rules

import android.content.SharedPreferences
import androidx.core.content.edit
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.database.RulesRepository
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.rules.defaultRuleLanguage
import com.absinthe.libchecker.utils.SPUtils
import com.absinthe.libchecker.utils.observeValues
import java.util.Locale

class GlobalRuleSettingsRepository(
  private val preferences: SharedPreferences = SPUtils.sp
) : RuleSettingsRepository {
  override val remoteRepository: String
    get() = preferences.getString(Constants.PREF_RULES_REPO, Constants.REPO_GITLAB).orEmpty()

  override var preferredRuleLanguage: String
    get() = preferences.getString(Constants.PREF_RULE_LANGUAGE, "").orEmpty()
      .ifEmpty { defaultRuleLanguage(Locale.getDefault()) }
    set(value) {
      preferences.edit { putString(Constants.PREF_RULE_LANGUAGE, value) }
    }

  override val activeRuleVersion get() = RulesRepository.activeVersion

  override val ruleLanguage = preferences.observeValues(Constants.PREF_RULE_LANGUAGE) { preferredRuleLanguage }

  override fun selectRemoteRepository(repository: String) {
    preferences.edit { putString(Constants.PREF_RULES_REPO, repository) }
    RulesRepository.setRemoteRepo(repository)
  }
}
