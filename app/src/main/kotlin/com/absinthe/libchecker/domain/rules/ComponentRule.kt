package com.absinthe.libchecker.domain.rules

import com.absinthe.libchecker.annotation.ACTION_IN_RULES
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.rulesbundle.Rule

internal suspend fun matchComponentRule(
  name: String,
  @LibType type: Int,
  lookup: suspend (String, Int, Boolean) -> Rule?,
  actions: suspend () -> Iterable<String>
): Rule? {
  if (!name.startsWith(".")) lookup(name, type, true)?.let { return it }
  for (action in actions()) {
    lookup(action, ACTION_IN_RULES, false)?.let { return it }
  }
  return null
}
