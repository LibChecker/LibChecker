package com.absinthe.libchecker.domain.snapshot.list.model

import com.absinthe.libchecker.domain.snapshot.display.SnapshotDashboardCount
import com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotUiState
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.model.snapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDropTarget
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SnapshotRowSelectionTest {
  @Test fun searchKeepsEitherLabelAndIncompleteEvidenceInStableOrder() {
    val old = snapshotDiffItem().copy(labelDiff = SnapshotDiffItem.DiffNode("before", "after"))
    val partial = old.copy(packageName = "other", changed = 0, activitiesIncomplete = true)
    val unchanged = old.copy(packageName = "unchanged", changed = 0)
    val latest = old.copy(packageName = "latest", updateTime = 5)
    val rows = listOf(old, unchanged, partial, latest)
    for (query in listOf("BEFORE", "After")) {
      assertEquals(listOf(latest, old, partial), SnapshotListContent.selectItems(rows, query, true))
    }
    assertEquals(listOf(unchanged), SnapshotListContent.selectItems(rows, "unchanged", false))
  }

  @Test fun aNewRevisionAtTheSameTimestampCannotInheritOldDashboardData() {
    val target = SnapshotDropTarget(1L, "first")
    val state = SnapshotUiState(
      timestamp = 1L,
      count = SnapshotDashboardCount(3, 4),
      systemProps = listOf(SnapshotSystemPropChange(SnapshotSystemProp.BUILD_ID, "old", "new")),
      dropTarget = target,
      query = "example"
    )
    val loading = state.begin(CaptureState.Running("capture", 23))
    val rows = SnapshotListContent(emptyList(), SnapshotListRenderState(), false)
    assertEquals(23, loading.progress)
    assertSame(state.count, loading.publish(1L, target, rows).count)
    val fresh = loading.publish(1L, target.copy(revision = "second"), rows)
    assertNull(fresh.count)
    assertTrue(fresh.systemProps.isEmpty())
    assertEquals("example", fresh.query)
    assertSame(rows, fresh.rows)
  }
}
