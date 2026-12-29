package com.absinthe.libchecker.domain.app.detail.model

import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.EmptyRuleCatalog
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleInfo
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.runBlocking

class ComponentMenuStateTest {
  private val catalog = object : RuleCatalog by EmptyRuleCatalog {
    override suspend fun getRule(name: String, type: Int, regex: Boolean): RuleInfo {
      val label = if (name.startsWith("androidx.work.")) "Work from catalog" else "Messaging from catalog"
      return RuleInfo(name, type, label, AndroidRuleIcon(1, false))
    }
  }

  @Test
  fun preservesExistingOptionsAndAllPreviewStates() = runBlocking {
    val state = buildComponentMenuState(AdvancedOptions.MARK_EXPORTED, false, loadComponentDemo(catalog))
    assertEquals(
      listOf(AdvancedOptions.MARK_EXPORTED, AdvancedOptions.MARK_DISABLED, AdvancedOptions.SHOW_MARKED_LIB),
      state.componentOptions.map { it.option }
    )
    assertEquals(listOf(true, false, false), state.componentOptions.map { it.isChecked })
    assertEquals(
      listOf(
        "androidx.work.impl.background.systemjob.SystemJobService" to EXPORTED,
        "com.google.firebase.messaging.FirebaseMessagingService" to DISABLED,
        ".domain.app.detail.ui.AppDetailActivity" to null
      ),
      state.demo.items.map { it.item.name to it.item.source }
    )
    assertFalse(state.colorfulRuleIcon)
  }

  @Test
  fun previewShowsRecognizedAndUnrecognizedRowsInBothOrdersAndTwoProcesses() = runBlocking {
    val demo = loadComponentDemo(catalog)
    val items = demo.items
    assertEquals(listOf(0, 1, null, null), demo.grouped.map { it.group?.index })
    assertEquals(demo.grouped.first().item.name, demo.grouped.first().group?.rule?.libName)
    assertEquals(listOf(null, null, null, null), loadComponentDemo(EmptyRuleCatalog).grouped.map { it.rule })
    val recognized = items.sortedForDetail(SERVICE, recognizedFirst = true)
    val descending = items.sortedForDetail(SERVICE, recognizedFirst = false)
    assertEquals(listOf("Work from catalog", "Messaging from catalog", null), recognized.map { it.rule?.label })
    assertEquals(listOf(EXPORTED, DISABLED, null), recognized.map { it.item.source })
    assertEquals(listOf(DISABLED, EXPORTED, null), descending.map { it.item.source })
    assertEquals(listOf(":sync", ":push", null), recognized.map { it.item.process })
  }
}
