package com.absinthe.libchecker.domain.rules

/** Feed entries in catalog priority order. Each type has its own exact and pattern lookups. */
class RuleMatcher {
  private val exact = mutableMapOf<Int, MutableMap<String, RuleInfo>>()
  private val patterns = mutableMapOf<Int, MutableList<Pair<RulePattern, RuleInfo>>>()

  fun add(rule: RuleInfo, regex: Boolean) {
    val name = rule.libName
    val type = rule.libType
    exact.getOrPut(type) { hashMapOf() }[name] = rule
    if (regex) {
      patterns.getOrPut(type) { mutableListOf() }.add(RulePattern(portablePattern(name)) to rule)
    }
  }

  fun match(name: String, type: Int, regex: Boolean): RuleInfo? {
    exact[type]?.get(name)?.let { return it }
    if (!regex || name.any { it in "\n\r\u0085\u2028\u2029" }) return null
    return patterns[type]?.firstOrNull { it.first.matches(name) }?.second?.copy(libName = name)
  }

  // Match Rules' ASCII digit semantics on Android ICU, including character classes.
  private fun portablePattern(pattern: String) = buildString {
    var inClass = false
    var i = 0
    while (i < pattern.length) {
      val c = pattern[i++]
      if (c == '\\' && i < pattern.length) {
        val escaped = pattern[i++]
        if (escaped == 'd') append(if (inClass) "0-9" else "[0-9]") else append(c).append(escaped)
      } else {
        if (c == '[') inClass = true
        if (c == ']') inClass = false
        append(c)
      }
    }
  }
}

// Only reject impossible matches. Keep the original regex and priority for all candidates.
internal class RulePattern(expression: String) {
  private val pattern = Regex(expression)
  private val prefix = requiredPrefix(expression)

  fun matches(name: String): Boolean = name.startsWith(prefix) && pattern.matches(name)

  private fun requiredPrefix(expression: String): String {
    // Alternatives and inline options can bypass a literal or change case sensitivity.
    if ('|' in expression || "(?" in expression) return ""
    val literal = StringBuilder()
    var i = if (expression.startsWith('^')) 1 else 0
    while (i < expression.length) {
      val c = expression[i++]
      when {
        c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "_-/" -> literal.append(c)

        c == '\\' && expression.getOrNull(i) == '.' -> {
          literal.append('.')
          i++
        }

        else -> {
          if (c in "?*{" && literal.isNotEmpty()) literal.deleteAt(literal.lastIndex)
          break
        }
      }
    }
    return literal.toString()
  }
}
