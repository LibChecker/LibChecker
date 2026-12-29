package com.absinthe.libchecker.domain.rules

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RuleMatcherTest {
  @Test fun exactMatchesWinAndRegexPriorityFollowsCatalogOrderWithinEachType() {
    val matcher = RuleMatcher()
    matcher.add(RuleInfo("sdk.*", 1, "first"), true)
    matcher.add(RuleInfo("sdk[0-9]+", 1, "second"), true)
    matcher.add(RuleInfo("sdk1", 1, "exact"), false)
    matcher.add(RuleInfo("sdk1", 2, "other"), false)

    assertEquals("exact", matcher.match("sdk1", 1, true)?.label)
    assertEquals("other", matcher.match("sdk1", 2, true)?.label)
    assertEquals(RuleInfo("sdk2", 1, "first"), matcher.match("sdk2", 1, true))
    assertNull(matcher.match("sdk2", 1, false))
    assertNull(matcher.match("sdk2", 2, true))
    assertNull(matcher.match("sdk\n", 1, true))
  }

  @Test fun digitClassesOnlyMatchAscii() {
    val matcher = RuleMatcher()
    matcher.add(RuleInfo("""sdk\d[\d]""", 1, "digits"), true)
    assertEquals("digits", matcher.match("sdk12", 1, true)?.label)
    assertNull(matcher.match("sdk１2", 1, true))
    assertNull(matcher.match("sdk1２", 1, true))
  }
}
