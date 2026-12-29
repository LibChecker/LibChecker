package com.absinthe.libchecker.domain.rules

import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.domain.app.AnalysisSource

interface RuleCatalog : ReferenceRuleCatalog {
  suspend fun getRule(name: String, @LibType type: Int, regex: Boolean): RuleInfo?

  // Single-language catalogs use the same label. Missing entries indicate an incomplete read.
  suspend fun alternateLabels(rules: Set<RuleInfo>): Map<RuleInfo, String> = rules.associateWith { it.label }

  fun requiresNativeLibValidation(nativeLib: String): Boolean = false

  suspend fun getNativeRules(
    names: Collection<String>,
    source: AnalysisSource,
    onIncomplete: () -> Unit
  ): Map<String, RuleInfo?>

  fun checkNativeLibValidations(
    source: AnalysisSource,
    nativeLibs: Collection<String>,
    otherNativeLibNames: Collection<String>? = null,
    onIncomplete: () -> Unit = {},
    checkCancelled: () -> Unit = {}
  ): Map<String, Boolean>
}
