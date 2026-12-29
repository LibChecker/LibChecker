package com.absinthe.libchecker.domain.monitor

import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.RuleInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NativeSessionTest {
  private val session = NativeSession()
  private val process = NativeProcess(10070, 70, 10)
  private fun hit(label: String, now: Long, owner: NativeProcess = process, lib: String = "lib$label.so") = session.accept(owner, "app", RuleInfo(lib, NATIVE, label, AndroidRuleIcon(1, false)), now)

  @Test
  fun duplicateRulesDoNotExtendCardAndRestartAllowsAnotherMatch() {
    assertEquals(3000L, hit("VLC", 0)?.expires)
    assertNull(hit("VLC", 1000, lib = "libvlcjni.so"))
    assertNull(hit("VLC", 2000, process.copy(pid = 71)))
    assertNull(hit("VLC", 5000))
    assertEquals(8000L, hit("VLC", 5000, process.copy(started = 5000))?.expires)
  }

  @Test
  fun screenOffDropsTheVisibleGroupButKeepsLiveProcessHistory() {
    hit("A", 0)
    session.clear()
    assertNull(hit("A", 1000))
    assertEquals(listOf("B"), hit("B", 1100)?.rules?.map { it.label })
    assertEquals(listOf("A"), hit("A", 5000, process.copy(started = 4900))?.rules?.map { it.label })
  }

  @Test
  fun ruleRefreshAllowsTheSameProcessToMatchAgain() {
    hit("A", 0)
    session.clear(rulesChanged = true)
    assertEquals(listOf("A"), hit("A", 1000)?.rules?.map { it.label })
  }

  @Test
  fun dismissingAnOlderCardDoesNotMuteTheNextApp() {
    val visible = requireNotNull(hit("A", 0))
    val next = process.copy(uid = 10071, pid = 71)
    val rule = visible.rules.first()
    session.accept(next, "next", rule, 100)
    assertEquals(false, session.dismiss(visible.pkg, rule, 200))
    val group = session.accept(next, "next", rule.copy(label = "B"), 300)
    assertEquals(listOf("B", "A"), group?.rules?.map { it.label })
  }

  @Test
  fun slidingWindowHasHardLimitAndDismissalMutesBurst() {
    hit("A", 0)
    assertEquals(listOf("B", "A"), hit("B", 2100)?.rules?.map { it.label })
    assertEquals(7000L, hit("C", 4900)?.expires)
    val visible = requireNotNull(hit("D", 7000))
    assertEquals(1, visible.rules.size)
    session.dismiss(visible.pkg, visible.rules.first(), 7100)
    assertNull(hit("E", 8100))
    assertEquals(1, hit("F", 10400)?.rules?.size)
  }
}
