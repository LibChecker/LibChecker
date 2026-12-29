package com.absinthe.libchecker.domain.rules

import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.rules.RuleInfo

internal object EmptyRuleCatalog : RuleCatalog {
  override suspend fun getRule(name: String, @LibType type: Int, regex: Boolean): RuleInfo? = null

  override suspend fun getReferenceRule(name: String, @LibType type: Int, onIncomplete: () -> Unit): RuleInfo? = null

  override suspend fun getNativeRules(
    names: Collection<String>,
    source: AnalysisSource,
    onIncomplete: () -> Unit
  ): Map<String, RuleInfo?> = emptyMap()

  override fun checkNativeLibValidations(
    source: AnalysisSource,
    nativeLibs: Collection<String>,
    otherNativeLibNames: Collection<String>?,
    onIncomplete: () -> Unit,
    checkCancelled: () -> Unit
  ): Map<String, Boolean> = nativeLibs.associateWith { true }
}
