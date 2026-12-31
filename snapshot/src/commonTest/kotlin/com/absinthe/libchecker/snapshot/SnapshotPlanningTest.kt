package com.absinthe.libchecker.snapshot

import com.absinthe.libchecker.domain.snapshot.comparison.model.PreparedSnapshotArchive
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonKey
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonPlan
import com.absinthe.libchecker.domain.snapshot.comparison.model.historicalCandidates
import com.absinthe.libchecker.domain.snapshot.comparison.model.liveSnapshotCandidates
import com.absinthe.libchecker.domain.snapshot.comparison.model.planSnapshotComparison
import com.absinthe.libchecker.protocol.Snapshot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class SnapshotPlanningTest {
  private fun archive(name: String) = object : PreparedSnapshotArchive {
    override val snapshotItem = ArchiveRecord(Snapshot(packageName = name))
  }

  private fun key(name: String) = SnapshotComparisonKey(Long.MAX_VALUE, name, 7, 5, false, 12)

  @Test fun timestampOrderDoesNotChangeArchiveDirection() = runBlocking {
    val reads = mutableListOf<Pair<Long, String>>()
    val past = ArchiveRecord(Snapshot(packageName = "example", timeStamp = 5))
    val apk = archive("example")
    suspend fun plan(a: Long, b: Long, left: PreparedSnapshotArchive? = null, right: PreparedSnapshotArchive? = null) = planSnapshotComparison(a, b, left, right) { time, name ->
      reads += time to name
      past.takeIf { time == 5L }
    }

    assertEquals(SnapshotComparisonPlan.TimestampRange(5, 12), plan(12, 5))
    assertNull(plan(5, 5))
    assertNull(plan(5, -1))
    assertTrue(assertIs<SnapshotComparisonPlan.ArchivePair>(plan(-1, -1, apk, archive("other"))).requiresDifferentPackageConfirmation)
    assertFalse(assertIs<SnapshotComparisonPlan.ArchivePair>(plan(-1, -1, apk, archive("example"))).requiresDifferentPackageConfirmation)
    assertTrue(reads.isEmpty())

    val first = assertIs<SnapshotComparisonPlan.SnapshotLists>(plan(-1, 5, apk)).lists
    val second = assertIs<SnapshotComparisonPlan.SnapshotLists>(plan(5, -1, right = apk)).lists
    assertSame(apk.snapshotItem, first.left.single())
    assertSame(past, first.right.single())
    assertSame(past, second.left.single())
    assertSame(apk.snapshotItem, second.right.single())
    assertTrue(assertIs<SnapshotComparisonPlan.SnapshotLists>(plan(6, -1, right = apk)).lists.left.isEmpty())
    assertEquals(listOf(5L to "example", 5L to "example", 6L to "example"), reads)
  }

  @Test fun historicalReadsKeepTheWinningRowAndIgnoreSizeOnlyChanges() {
    val previous = listOf(key("changed").copy(id = 1), key("gone"), key("changed"), key("same")).associateBy { it.packageName }
    val current = listOf(key("same").copy(packageSize = 999, isArchived = true), key("changed").copy(lastUpdatedTime = 8), key("added")).associateBy { it.packageName }
    assertEquals(listOf(key("changed"), key("gone")), historicalCandidates(previous, current).values.toList())
    assertEquals(listOf("changed", "added"), historicalCandidates(current, previous).keys.toList())
  }

  @Test fun liveCandidatesPreserveOrderingAndDoNotProbeTrackedOrMissingPackages() {
    val previous = listOf("gone", "tracked", "changed", "same").associateWith(::key)
    val installed = listOf("same", "addedB", "changed", "addedA", "tracked").associateWith { it }
    val probed = mutableListOf<String>()
    fun select(name: String?) = liveSnapshotCandidates(previous, installed, setOf("tracked"), name, {}) { app, _ ->
      probed += app
      app == "changed"
    }

    val full = select(null)
    assertEquals(listOf("gone", "tracked", "changed"), full.baseline.keys.toList())
    assertEquals(listOf("addedB", "addedA", "tracked", "changed"), full.scanNames)
    assertEquals(listOf("changed", "same"), probed)
    probed.clear()
    assertEquals(listOf("addedA"), select("addedA").scanNames)
    assertEquals(listOf("gone"), select("gone").baseline.keys.toList())
    assertEquals(listOf("tracked"), select("tracked").scanNames)
    assertTrue(probed.isEmpty())
  }
}
