package com.absinthe.libchecker.domain.snapshot.list.model

import kotlin.test.Test
import kotlin.test.assertEquals

class SnapshotMenuLayoutItemTest {

  @Test
  fun buildsDemoAndOptionsLayoutItems() {
    val demoDisplayData = createSnapshotItemDisplayData("Example")

    val items = buildSnapshotMenuLayoutItems(demoDisplayData)

    assertEquals(
      listOf(
        SnapshotMenuLayoutItem.Demo(demoDisplayData),
        SnapshotMenuLayoutItem.Options
      ),
      items
    )
  }
}
