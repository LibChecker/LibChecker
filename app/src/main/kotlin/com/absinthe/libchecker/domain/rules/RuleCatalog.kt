package com.absinthe.libchecker.domain.rules

import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.rulesbundle.Rule

interface RuleCatalog {
  suspend fun getRule(name: String, @LibType type: Int, regex: Boolean): Rule?

  suspend fun getReferenceRule(name: String, @LibType type: Int): Rule?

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
