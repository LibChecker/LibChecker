package com.absinthe.libchecker.domain.app.detail.model

import kotlin.test.Test
import kotlin.test.assertEquals

class AppDetailToolbarItemTest {

  @Test
  fun stableIdDoesNotChangeWithVisibleLabel() {
    val item = AppDetailToolbarItem(
      action = AppDetailToolbarAction.COMPARE,
      iconRes = 1,
      label = "Compare"
    )

    assertEquals(item.stableId, item.copy(label = "Compare with current").stableId)
  }

  @Test
  fun actionsHaveDistinctStableIds() {
    val ids = AppDetailToolbarAction.entries.map { action ->
      AppDetailToolbarItem(action, iconRes = 1, label = action.name).stableId
    }

    assertEquals(AppDetailToolbarAction.entries.size, ids.distinct().size)
  }
}
