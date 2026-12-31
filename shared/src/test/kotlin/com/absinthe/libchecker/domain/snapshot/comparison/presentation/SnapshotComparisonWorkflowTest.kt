package com.absinthe.libchecker.domain.snapshot.comparison.presentation

import com.absinthe.libchecker.domain.snapshot.SnapshotComparisonSource
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonInputs
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonPlan
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonSide
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

class SnapshotComparisonWorkflowTest {
  @Test
  fun reversedHistoryStaysChronologicalWithoutReadingPackageRows() = runBlocking {
    val history = object : SnapshotComparisonSource {
      override fun observeTarget(requested: Long) = error("No dashboard")
      override fun observeTimeStamps() = error("No picker")
      override suspend fun getSnapshot(timestamp: Long, packageName: String) = error("No archive")
    }
    val workflow = SnapshotComparisonWorkflow(history) { _, _ -> error("Unexpected file access") }
    val inputs = SnapshotComparisonInputs().selectSnapshot(SnapshotComparisonSide.LEFT, 99).selectSnapshot(SnapshotComparisonSide.RIGHT, 50)
    assertEquals(SnapshotComparisonPlan.TimestampRange(50, 99), workflow.buildPlan(inputs, null, null))
    assertNull(workflow.buildPlan(inputs.selectSnapshot(SnapshotComparisonSide.LEFT, 50), null, null))
  }
}
