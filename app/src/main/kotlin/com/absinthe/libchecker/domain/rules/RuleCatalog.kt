package com.absinthe.libchecker.domain.rules

import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.rulesbundle.Rule

data class ReferenceRuleQuery(val name: String, @LibType val type: Int)

data class ReferenceRuleResult(val rule: Rule?, val complete: Boolean)

interface BatchRuleCatalog {
  suspend fun getReferenceRules(queries: List<ReferenceRuleQuery>): List<ReferenceRuleResult>
}

interface RuleCatalog {
  suspend fun getRule(name: String, @LibType type: Int, regex: Boolean): Rule?

  // Single-language catalogs use the same label. Missing entries indicate an incomplete read.
  suspend fun alternateLabels(rules: Set<Rule>): Map<Rule, String> = rules.associateWith { it.label }

  // A null result is a cacheable miss only when onIncomplete was not invoked.
  suspend fun getReferenceRule(name: String, @LibType type: Int, onIncomplete: () -> Unit = {}): Rule?

  fun requiresNativeLibValidation(nativeLib: String): Boolean = false

  suspend fun getNativeRules(
    names: Collection<String>,
    source: AnalysisSource,
    onIncomplete: () -> Unit
  ): Map<String, Rule?>

  fun checkNativeLibValidations(
    source: AnalysisSource,
    nativeLibs: Collection<String>,
    otherNativeLibNames: Collection<String>? = null,
    onIncomplete: () -> Unit = {},
    checkCancelled: () -> Unit = {}
  ): Map<String, Boolean>
}
