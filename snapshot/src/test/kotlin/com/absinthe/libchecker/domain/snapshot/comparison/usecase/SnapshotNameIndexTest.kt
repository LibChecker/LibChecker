package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SnapshotNameIndexTest {
  private data class Entry(val name: String, val size: Int)

  @Test
  fun remainingDuplicateRowsKeepTheirOrderAndOriginalValues() {
    val first = Entry("a", 1)
    val second = Entry("a", 2)
    val other = Entry("b", 3)
    val index = SnapshotNameIndex(listOf(first, other, second), Entry::name)
    assertEquals(first, index.match("a"))
    assertNull(index.match("missing"))
    assertEquals(listOf(other, second), index.remainingItems())
    assertEquals(first, index.match("a"))
    assertEquals(first, index.match("a"))
    assertEquals(listOf(other), index.remainingItems())
  }
}
