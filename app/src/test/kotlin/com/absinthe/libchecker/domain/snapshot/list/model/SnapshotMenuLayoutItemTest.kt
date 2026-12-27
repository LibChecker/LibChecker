package com.absinthe.libchecker.domain.snapshot.list.model

import org.junit.Assert.assertEquals
import org.junit.Test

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
