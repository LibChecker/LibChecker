package com.absinthe.libchecker.domain.snapshot.list.ui.adapter

import com.absinthe.libchecker.domain.snapshot.SnapshotListDisplayOptions
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotListContent
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotListRenderState
import com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotUiState
import com.absinthe.libchecker.domain.snapshot.list.ui.snapshotRowChanges
import com.absinthe.libchecker.domain.snapshot.list.usecase.stableSnapshotDiffItemIdFor
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.model.snapshotDiffItem
import com.absinthe.libchecker.utils.JsonUtil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class SnapshotDiffUtilTest {

  @Test
  fun recoveryRebindsEvenWithEqualCountsAndLegacyPayloadsRemainComplete() {
    val old = snapshotDiffItem("[]").copy(changed = 0)
    val partial = old.copy(activitiesIncomplete = true)
    assertEquals(partial, JsonUtil.json.decodeFromString<SnapshotDiffItem>(JsonUtil.json.encodeToString(partial)))
    val unavailable = old.copy(otherDetailsIncomplete = true)
    assertEquals(unavailable, JsonUtil.json.decodeFromString<SnapshotDiffItem>(JsonUtil.json.encodeToString(unavailable)))
    assertFalse(SnapshotDiffUtil().areContentsTheSame(unavailable, old))
    val legacy = JsonUtil.json.encodeToString(old).replace(",\"activitiesIncomplete\":false", "").replace(",\"otherDetailsIncomplete\":false", "")
    assertFalse("activitiesIncomplete" in legacy)
    assertEquals(old, JsonUtil.json.decodeFromString<SnapshotDiffItem>(legacy))
    assertFalse(SnapshotDiffUtil().areContentsTheSame(partial, old))
  }

  @Test
  fun dexContentChangeRebindsWhenIndicatorCountIsStable() {
    val oldItem = snapshotDiffItem("[{\"name\":\"base/classes.dex\",\"size\":1}]")
    val newItem = snapshotDiffItem("[{\"name\":\"base/classes.dex\",\"size\":2}]")

    assertFalse(SnapshotDiffUtil().areContentsTheSame(oldItem, newItem))
  }

  @Test
  fun onlyCommittedRemovalsAnimateAndOnlyRetainedRowsNeedHighlightUpdates() {
    val first = snapshotDiffItem("[]")
    val second = first.copy(packageName = "other")
    fun state(items: List<SnapshotDiffItem>, query: String = "") = SnapshotUiState(
      timestamp = 1L,
      rows = SnapshotListContent(items, SnapshotListRenderState(highlightText = query), hideUnchanged = false)
    )
    val before = state(listOf(first, second))
    val deleted = state(listOf(first.copy(deleted = true), second))
    assertEquals(listOf(stableSnapshotDiffItemIdFor(first)), snapshotRowChanges(before, deleted).removals)
    assertEquals(emptyList<Long>(), snapshotRowChanges(null, deleted).removals)
    assertEquals(emptyList<Long>(), snapshotRowChanges(deleted, deleted).removals)
    assertEquals(emptyList<Long>(), snapshotRowChanges(before, deleted.copy(timestamp = 2L)).removals)

    val filtered = state(listOf(second), "other")
    assertEquals(emptyList<Long>(), snapshotRowChanges(before, filtered).removals)
    assertEquals(listOf(0), snapshotRowChanges(before, filtered).rebind)
  }

  @Test
  fun changingSizeUnitsRebindsUnchangedRowsWithoutRemovalAnimation() {
    val items = listOf(snapshotDiffItem("[]"))
    fun state(iec: Boolean): SnapshotUiState {
      val render = SnapshotListRenderState(displayOptions = SnapshotListDisplayOptions(useIecUnits = iec))
      return SnapshotUiState(rows = SnapshotListContent(items, render, false))
    }
    val changes = snapshotRowChanges(state(false), state(true))
    assertEquals(listOf(0), changes.rebind)
    assertEquals(emptyList<Long>(), changes.removals)
  }
}
