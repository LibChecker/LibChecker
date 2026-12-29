package com.absinthe.libchecker.domain.rules

import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals

class RulePatternTest {
  @Test
  fun prefixCannotExcludeOptionalEscapedOrAlternativeMatches() {
    val expressions = listOf(
      "foo|bar", "(?i)Abc", "ab?c", "ab*c", "ab{0,3}c", "a\\.?c", "^a\\.b.*", "abc[0-9]+", "libfoo(.*)\\.so", ".*", "α.*"
    )
    val inputs = listOf("", "bar", "abc", "ABC", "ac", "a.c", "a.b", "abc3", "libfoo.so", "αβ")
    for (expression in expressions) {
      val expected = Pattern.compile(expression)
      val actual = RulePattern(expression)
      for (input in inputs) {
        assertEquals(expected.matcher(input).matches(), actual.matches(input), message = "$expression / $input")
      }
    }
  }
}
