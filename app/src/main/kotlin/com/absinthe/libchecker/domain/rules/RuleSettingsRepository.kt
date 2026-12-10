package com.absinthe.libchecker.domain.rules

import kotlinx.coroutines.flow.Flow

interface RuleSettingsRepository {
  val remoteRepository: String
  fun selectRemoteRepository(repository: String)
  var preferredRuleLanguage: String
  val ruleLanguage: Flow<String>
}
