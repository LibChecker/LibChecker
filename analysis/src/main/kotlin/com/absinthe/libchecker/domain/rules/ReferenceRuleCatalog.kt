package com.absinthe.libchecker.domain.rules

data class ReferenceRuleQuery(val name: String, val type: Int)

data class ReferenceRuleResult(val rule: RuleInfo?, val complete: Boolean)

interface BatchRuleCatalog {
  suspend fun getReferenceRules(queries: List<ReferenceRuleQuery>): List<ReferenceRuleResult>
}

interface ReferenceRuleCatalog {
  // A null result is a cacheable miss only when onIncomplete was not invoked.
  suspend fun getReferenceRule(name: String, type: Int, onIncomplete: () -> Unit = {}): RuleInfo?
}
