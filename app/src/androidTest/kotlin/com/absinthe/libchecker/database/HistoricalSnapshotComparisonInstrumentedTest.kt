package com.absinthe.libchecker.database

import android.database.sqlite.SQLiteBlobTooBigException
import android.os.SystemClock
import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.snapshot.LocalSnapshotRepository
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotListsUseCase
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.track.usecase.CompareTrackedSnapshotListsUseCase
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HistoricalSnapshotComparisonInstrumentedTest {
  private val compareLists = CompareSnapshotListsUseCase(CompareSnapshotItemsUseCase())

  @Test
  fun comparesTwoThousandPackagesAtThreeChangeDensities() = withDatabase { dao ->
    val counted = CountingDao(dao)
    val repository = LocalSnapshotRepository(counted)
    val compare = CompareTrackedSnapshotListsUseCase(repository, compareLists)
    val packages = 2_000
    val components = (1..24).joinToString(prefix = "[", postfix = "]") { "\"example.Component$it\"" }
    suspend fun insert(timestamp: Long, changed: Int) {
      (0 until packages).chunked(100).forEach { batch ->
        dao.insertSnapshots(
          batch.map { i ->
            row("test.app$i", timestamp, if (i < changed) 2 else 1).copy(activities = components)
          }
        )
      }
    }
    insert(1, 0)
    dao.insert(TrackItem("test.app0"))

    for (changed in listOf(0, 20, packages)) {
      val time = 2L + changed
      insert(time, changed)
      suspend fun original() = compare(repository.getSnapshots(1), repository.getSnapshots(time))
      suspend fun optimized() = compare.byTimestamp(1, time)

      // Compare every field and its position. Also warm both paths before sampling either.
      val expectedNames = (0 until changed).map { "test.app$it" }.sorted()
      assertEquals(expectedNames, requireNotNull(original()).map { it.packageName })
      assertEquals(original(), optimized())
      // Reverse order on the second pair to reduce order bias. Outputs from one sample
      // must be released before measuring the other path's heap.
      for (path in listOf("original", "optimized", "optimized", "original")) {
        counted.fullRows = 0
        measure(path, changed, counted) {
          val result = if (path == "original") original() else optimized()
          assertEquals(changed, requireNotNull(result).size)
        }
        assertEquals(if (path == "original") 2 * packages else 2 * changed, counted.fullRows)
      }
      dao.deleteSnapshots(time)
    }
  }

  @Test
  fun preservesOrderingLastDuplicateTrackingAndMissingSide() = withDatabase { dao ->
    val repository = LocalSnapshotRepository(dao)
    val compare = CompareTrackedSnapshotListsUseCase(repository, compareLists)
    dao.insertSnapshots(
      listOf(
        row("removed", 1),
        row("changed", 1),
        row("changed", 1, 3),
        row("stable", 1),
        row("added", 2),
        row("stable", 2),
        row("changed", 2, 2),
        row("changed", 2, 4)
      )
    )
    dao.insert(TrackItem("changed"))
    val rows = requireNotNull(compare.byTimestamp(1, 2))
    assertEquals(compare(repository.getSnapshots(1), repository.getSnapshots(2)), rows)
    assertEquals(listOf("removed", "added", "changed"), rows.map { it.packageName })
    assertTrue(rows[0].deleted && rows[1].newInstalled && rows[2].isTrackItem)
    assertEquals(SnapshotDiffItem.DiffNode(3L, 4L), rows[2].versionCodeDiff)
    assertNull(compare.byTimestamp(1, 3))
    assertNull(compare.byTimestamp(3, 2))

    dao.insertSnapshots(listOf(row("stable", 3), row("stable", 4), row("only.addition", 4)))
    assertTrue(requireNotNull(compare.byTimestamp(3, 4)).single().newInstalled)
    assertTrue(requireNotNull(compare.byTimestamp(4, 3)).single().deleted)
  }

  @Test
  fun oversizedCandidateAndUnchangedSiblingPreserveWholeSideFallback() = withDatabase { dao ->
    val hugeServices = "[\"" + "s".repeat(4 * 1024 * 1024) + "\"]"
    for (wideChanged in listOf(false, true)) {
      val oldTime = if (wideChanged) 3L else 1L
      val newTime = oldTime + 1
      dao.insertSnapshots(
        listOf(
          row("large", oldTime).copy(services = hugeServices),
          row("large", newTime, if (wideChanged) 2 else 1),
          row("small", oldTime).copy(services = "[\"old\"]"),
          row("small", newTime, 2).copy(services = "[\"new\"]"),
          row("unchanged", oldTime),
          row("unchanged", newTime)
        )
      )
      // Exercise the actual platform first. Room drivers differ in whether a large
      // SQLite value passes through CursorWindow, so enforce the failing path too.
      val hugeId = dao.getComparisonKeys(oldTime).single { it.packageName == "large" }.id
      for (forceWindowFailure in listOf(false, true)) {
        val windowDao = object : LCDao by dao {
          override suspend fun getSnapshots(timestamp: Long): List<SnapshotItem> {
            if (forceWindowFailure && timestamp == oldTime) throw SQLiteBlobTooBigException()
            return dao.getSnapshots(timestamp)
          }

          override suspend fun getSnapshotsByIds(ids: List<Long>): List<SnapshotItem> {
            if (forceWindowFailure && hugeId in ids) throw SQLiteBlobTooBigException()
            return dao.getSnapshotsByIds(ids)
          }
        }
        val repository = LocalSnapshotRepository(windowDao)
        val compare = CompareTrackedSnapshotListsUseCase(repository, compareLists)
        val expected = compare(repository.getSnapshots(oldTime), repository.getSnapshots(newTime))
        val actual = requireNotNull(compare.byTimestamp(oldTime, newTime))
        assertEquals(expected, actual)
        if (forceWindowFailure) {
          val sibling = actual.single { it.packageName == "small" }
          assertEquals(SnapshotDiffItem.DiffNode("", "[\"new\"]"), sibling.servicesDiff)
        }
      }
    }
  }

  @Test
  fun readableWideNonCandidateOnlyAddsItsOwnProbe() = withDatabase { dao ->
    val mediumServices = "[\"" + "s".repeat(96 * 1024) + "\"]"
    for (time in 1L..2L) {
      dao.insertSnapshots(
        listOf(
          row("medium", time).copy(services = mediumServices),
          row("updated", time, time),
          row("stable", time),
          row("also.stable", time)
        )
      )
    }
    val counted = CountingDao(dao)
    val repository = LocalSnapshotRepository(counted)
    val compare = CompareTrackedSnapshotListsUseCase(repository, compareLists)
    val expected = compare(repository.getSnapshots(1), repository.getSnapshots(2))
    counted.fullRows = 0
    assertEquals(expected, compare.byTimestamp(1, 2))
    // Each side reads its one candidate and probes the readable wide row.
    assertEquals(4, counted.fullRows)
  }

  private class CountingDao(private val dao: LCDao) : LCDao by dao {
    var fullRows = 0

    override suspend fun getSnapshots(timestamp: Long): List<SnapshotItem> = dao.getSnapshots(timestamp).also { fullRows += it.size }

    override suspend fun getSnapshotsByIds(ids: List<Long>): List<SnapshotItem> = dao.getSnapshotsByIds(ids).also { fullRows += it.size }
  }

  private suspend fun measure(path: String, changed: Int, dao: CountingDao, run: suspend () -> Unit) {
    val runtime = Runtime.getRuntime()
    fun heap() = runtime.totalMemory() - runtime.freeMemory()
    runtime.gc()
    val before = heap()
    var peak = before
    val sampler = thread(name = "snapshot-comparison-heap") {
      try {
        while (!Thread.currentThread().isInterrupted) {
          peak = maxOf(peak, heap())
          Thread.sleep(2)
        }
      } catch (_: InterruptedException) {
        // The measured operation has finished.
      }
    }
    val start = SystemClock.elapsedRealtimeNanos()
    try {
      run()
    } finally {
      val elapsedMs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000
      sampler.interrupt()
      sampler.join()
      peak = maxOf(peak, heap())
      println("SNAPSHOT_COMPARE path=$path changed=$changed fullRows=${dao.fullRows} heapBeforeBytes=$before heapPeakBytes=$peak elapsedMs=$elapsedMs")
    }
  }

  private fun row(name: String, time: Long, version: Long = 1) = SnapshotItem(
    id = null, packageName = name, timeStamp = time, label = name,
    versionName = "v$version", versionCode = version, isArchived = false, installedTime = 1,
    lastUpdatedTime = version, isSystem = false, abi = 0, targetApi = 34, nativeLibs = "[]",
    services = "[]", activities = "[]", receivers = "[]", providers = "[]",
    permissions = "[]", metadata = "[]", packageSize = 1024, compileSdk = 34, minSdk = 24
  )

  private fun withDatabase(block: suspend (LCDao) -> Unit) = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      block(database.lcDao())
    } finally {
      database.close()
    }
  }
}
