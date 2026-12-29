package com.absinthe.libchecker.domain.monitor

import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.RuleInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

class MonitorRulesTest {
  private val rule = RuleInfo("liba.so", NATIVE, "SDK", AndroidRuleIcon(1, false))

  @Test
  fun cachesMatchesAndMissesByModeWithinEachSnapshot() = runBlocking {
    var calls = 0
    fun snapshot(language: String) = MonitorRules { _, type, regex ->
      calls++
      if (type == NATIVE && regex) rule.copy(label = language) else null
    }
    val first = snapshot("en")
    repeat(2) {
      assertEquals("en", first.find("liba.so", NATIVE, true)?.label)
      assertNull(first.find("liba.so", NATIVE, false))
      assertNull(first.find("liba.so", SERVICE, true))
    }
    assertEquals(3, calls)
    assertEquals("zh", snapshot("zh").find("liba.so", NATIVE, true)?.label)
    assertEquals("en", first.find("liba.so", NATIVE, true)?.label)
    assertEquals(4, calls)
  }

  @Test
  fun evictsLeastRecentlyUsedMiss() = runBlocking {
    var calls = 0
    val rules = MonitorRules { _, _, _ ->
      calls++
      null
    }
    repeat(512) { rules.find("$it", SERVICE, true) }
    for (name in listOf("0", "512", "0", "1")) rules.find(name, SERVICE, true)
    assertEquals(514, calls)
  }
}
