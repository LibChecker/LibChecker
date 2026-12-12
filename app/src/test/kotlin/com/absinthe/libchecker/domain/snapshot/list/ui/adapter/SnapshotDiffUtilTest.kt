package com.absinthe.libchecker.domain.snapshot.list.ui.adapter

import com.absinthe.libchecker.domain.snapshot.SnapshotListDisplayOptions
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotListContent
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotListRenderState
import com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotUiState
import com.absinthe.libchecker.domain.snapshot.list.ui.snapshotRowChanges
import com.absinthe.libchecker.domain.snapshot.list.usecase.stableSnapshotDiffItemIdFor
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.utils.JsonUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SnapshotDiffUtilTest {

  @Test
  fun recoveryRebindsEvenWithEqualCountsAndLegacyPayloadsRemainComplete() {
    val old = snapshotDiffItem("[]").copy(changed = 0)
    val partial = old.copy(activitiesIncomplete = true)
    val adapter = JsonUtil.moshi.adapter(SnapshotDiffItem::class.java)
    assertEquals(partial, adapter.fromJson(adapter.toJson(partial)))
    val unavailable = old.copy(otherDetailsIncomplete = true)
    assertEquals(unavailable, adapter.fromJson(adapter.toJson(unavailable)))
    assertFalse(SnapshotDiffUtil().areContentsTheSame(unavailable, old))
    val legacy = adapter.toJson(old).replace(",\"activitiesIncomplete\":false", "").replace(",\"otherDetailsIncomplete\":false", "")
    assertFalse("activitiesIncomplete" in legacy)
    assertEquals(old, adapter.fromJson(legacy))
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

  private fun snapshotDiffItem(dexInfo: String): SnapshotDiffItem {
    return SnapshotDiffItem(
      packageName = "com.example",
      updateTime = 1,
      labelDiff = SnapshotDiffItem.DiffNode("Example", "Example"),
      versionNameDiff = SnapshotDiffItem.DiffNode("1", "1"),
      versionCodeDiff = SnapshotDiffItem.DiffNode(1, 1),
      abiDiff = SnapshotDiffItem.DiffNode(0, 0),
      targetApiDiff = SnapshotDiffItem.DiffNode(35, 35),
      compileSdkDiff = SnapshotDiffItem.DiffNode(35, 35),
      minSdkDiff = SnapshotDiffItem.DiffNode(24, 24),
      nativeLibsDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
      servicesDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
      activitiesDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
      receiversDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
      providersDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
      permissionsDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
      metadataDiff = SnapshotDiffItem.DiffNode("[]", "[]"),
      packageSizeDiff = SnapshotDiffItem.DiffNode(1, 1),
      dexInfoDiff = SnapshotDiffItem.DiffNode(dexInfo, dexInfo),
      resourcesSizeDiff = SnapshotDiffItem.DiffNode(1, 1),
      changed = 1
    )
  }
}
