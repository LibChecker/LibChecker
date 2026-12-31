package com.absinthe.libchecker.domain.rules

import com.absinthe.libchecker.annotation.ACTION_IN_RULES

suspend fun matchComponentRule(
  name: String,
  type: Int,
  lookup: suspend (String, Int, Boolean) -> RuleInfo?,
  actions: suspend () -> Iterable<String>
): RuleInfo? {
  if (!name.startsWith(".")) lookup(name, type, true)?.let { return it }
  for (action in actions()) {
    lookup(action, ACTION_IN_RULES, false)?.let { return it }
  }
  return null
}
