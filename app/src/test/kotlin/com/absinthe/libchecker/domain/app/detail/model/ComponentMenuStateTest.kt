package com.absinthe.libchecker.domain.app.detail.model

import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.constant.options.AdvancedOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ComponentMenuStateTest {
  @Test
  fun preservesExistingOptionsAndAllPreviewStates() {
    val state = buildComponentMenuState(AdvancedOptions.MARK_EXPORTED, false)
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
      state.componentDemoItems.map { it.item.name to it.item.source }
    )
    assertFalse(state.colorfulRuleIcon)
  }

  @Test
  fun previewShowsRecognizedAndUnrecognizedRowsInBothOrdersAndTwoProcesses() {
    val items = buildComponentMenuState(0, false).componentDemoItems
    val recognized = items.sortedForDetail(SERVICE, recognizedFirst = true)
    val descending = items.sortedForDetail(SERVICE, recognizedFirst = false)
    assertEquals(listOf("Jetpack", "FCM", null), recognized.map { it.rule?.label })
    assertEquals(listOf(EXPORTED, DISABLED, null), recognized.map { it.item.source })
    assertEquals(listOf(DISABLED, EXPORTED, null), descending.map { it.item.source })
    assertEquals(listOf(":sync", ":push", null), recognized.map { it.item.process })
  }
}
