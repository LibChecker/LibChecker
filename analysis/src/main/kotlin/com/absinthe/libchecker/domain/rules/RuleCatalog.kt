package com.absinthe.libchecker.domain.rules

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

fun interface NativeRuleEvidence {
  fun findClasses(patterns: Set<String>, checkCancelled: () -> Unit, onIncomplete: () -> Unit): Set<String>
}

interface RuleCatalog : ReferenceRuleCatalog {
  suspend fun getRule(name: String, type: Int, regex: Boolean): RuleInfo?

  // Single-language catalogs use the same label. Missing entries indicate an incomplete read.
  suspend fun alternateLabels(rules: Set<RuleInfo>): Map<RuleInfo, String> = rules.associateWith { it.label }

  fun requiresNativeLibValidation(nativeLib: String): Boolean = NativeRuleValidation.requiresNativeLibValidation(nativeLib)

  suspend fun getNativeRules(
    names: Collection<String>,
    source: NativeRuleEvidence,
    onIncomplete: () -> Unit
  ): Map<String, RuleInfo?>

  fun checkNativeLibValidations(
    source: NativeRuleEvidence,
    nativeLibs: Collection<String>,
    otherNativeLibNames: Collection<String>? = null,
    onIncomplete: () -> Unit = {},
    checkCancelled: () -> Unit = {}
  ): Map<String, Boolean> = NativeRuleValidation.validateNativeLibraries(nativeLibs, otherNativeLibNames) { patterns ->
    source.findClasses(patterns, checkCancelled, onIncomplete)
  }
}

suspend fun RuleCatalog.resolveNativeRules(
  names: Collection<String>,
  source: NativeRuleEvidence,
  onIncomplete: () -> Unit,
  lookup: suspend (String) -> RuleInfo?
): Map<String, RuleInfo?> {
  val distinctNames = if (names is Set<String>) names else names.toSet()
  val rules = distinctNames.associateWith { lookup(it) }
  val namesToValidate = rules
    .filterValues { it != null }
    .keys
    .filter(::requiresNativeLibValidation)
  if (namesToValidate.isEmpty()) {
    return rules
  }

  val validationResults = checkNativeLibValidations(
    source = source,
    nativeLibs = namesToValidate,
    otherNativeLibNames = names,
    onIncomplete = onIncomplete,
    checkCancelled = currentCoroutineContext()::ensureActive
  )
  return rules.mapValues { (name, rule) ->
    rule?.takeIf { validationResults[name] != false }
  }
}
