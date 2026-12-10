package com.absinthe.libchecker.domain.rules

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine

interface RuleSettingsRepository {
  val remoteRepository: String
  fun selectRemoteRepository(repository: String)
  var preferredRuleLanguage: String
  val ruleLanguage: Flow<String>
  val activeRuleVersion: StateFlow<Int?>
}

data class RuleRevision(val language: String, val version: Int?)

val RuleSettingsRepository.ruleChanges: Flow<RuleRevision>
  get() = combine(ruleLanguage, activeRuleVersion, ::RuleRevision)
