package com.absinthe.libchecker.domain.snapshot.selection

import com.absinthe.libchecker.database.entity.TimeStampItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SnapshotSelectionTest {
  private val saved = object : SnapshotSelectionRepository {
    override var currentTimestamp = 12L
  }

  @Test
  fun restartKeepsValidSelectionAndRepairsMissingOrEmptyHistory() {
    val selection = SnapshotSelection(saved)
    val older = TimeStampItem(12, null, null)
    val newer = TimeStampItem(123, null, null)
    selection.reconcile(listOf(newer, older))
    assertEquals(12L, selection.timestamp.value)
    selection.reconcile(listOf(newer))
    val restarted = SnapshotSelection(saved)
    assertEquals(123L, restarted.timestamp.value)
    restarted.reconcile(emptyList())
    assertEquals(0L, saved.currentTimestamp)
  }

  @Test
  fun failedComparisonCannotRestoreOverNewerSelection() {
    val selection = SnapshotSelection(saved)
    selection.setCurrentTimestamp(123)
    assertFalse(selection.replaceIfSelected(12, 1))
    assertEquals(123L, selection.timestamp.value)
    assertEquals(123L, saved.currentTimestamp)
  }
}
