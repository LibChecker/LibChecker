package com.absinthe.libchecker.domain.app.list.model

import kotlin.test.Test
import kotlin.test.assertEquals

class AdvancedMenuLayoutItemTest {

  @Test
  fun buildsAdvancedMenuLayoutItemsInDisplayOrder() {
    assertEquals(
      listOf(
        AdvancedMenuLayoutItem.AppDemo,
        AdvancedMenuLayoutItem.ViewOptions,
        AdvancedMenuLayoutItem.Sort,
        AdvancedMenuLayoutItem.FilterOptions
      ),
      buildAdvancedMenuLayoutItems()
    )
  }
}
