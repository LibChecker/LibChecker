package com.absinthe.libchecker.database

import android.database.sqlite.SQLiteBlobTooBigException
import androidx.room3.Room
import androidx.room3.useWriterConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.snapshot.LocalSnapshotRepository
import com.absinthe.libchecker.data.snapshot.ProtoSnapshotArchiveCodec
import com.absinthe.libchecker.database.entity.SnapshotSummaryItem
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.snapshot.backup.archive.SnapshotArchiveUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemsUseCase
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureBaseline
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelectionRepository
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.RefreshSnapshotRepresentativeAppsUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.SelectSnapshotRepresentativeAppsUseCase
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SnapshotRepositoryInstrumentedTest {
  private val selection = object : SnapshotSelectionRepository {
    override var currentTimestamp = 12L
  }
  private val summary = SnapshotSummaryItem(
    id = 1, packageName = "com.example", timeStamp = 12, label = "Example",
    versionName = "1", versionCode = 1, isArchived = false, installedTime = 1,
    lastUpdatedTime = 1, isSystem = false, abi = 0, targetApi = 35, packageSize = 123,
    compileSdk = 35, minSdk = 24, dexInfo = "[1]", resourceInfo = "[2]",
    resourcesSize = 45, statsVersion = 2, dexStatsAvailable = true, resourceStatsAvailable = true
  )

  @Test
  fun backupRestorePreservesComparisonAcrossBatchesAndRepeatedImports() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    val baseline = File.createTempFile("archive", ".baseline", context.cacheDir)
    try {
      val dao = database.lcDao()
      val repository = LocalSnapshotRepository(dao, selection)
      val captureBaseline = SnapshotCaptureBaseline(baseline)
      val archive = SnapshotArchiveUseCase(
        repository,
        ProtoSnapshotArchiveCodec(),
        RefreshSnapshotRepresentativeAppsUseCase(repository, SelectSnapshotRepresentativeAppsUseCase()),
        captureBaseline,
        dao::restoreSnapshotArchive
      )
      val item = summary.toSnapshotItem().copy(
        id = null,
        dexInfo = "[]",
        resourceInfo = "[]",
        resourcesSize = 0,
        statsVersion = 0,
        dexStatsAvailable = false,
        resourceStatsAvailable = false
      )
      val times = listOf(12L, 123L)
      for (time in times) {
        dao.insert(TimeStampItem(time, null, null))
        dao.insertSnapshots(List(101) { item.copy(packageName = "example.app$it", timeStamp = time, versionCode = time) })
      }
      suspend fun compare() = requireNotNull(
        CompareSnapshotItemsUseCase()(
          repository.getSnapshot(12, "example.app100"),
          repository.getSnapshot(123, "example.app100"),
          emptySet()
        )
      )
      val before = compare()
      assertEquals(12L, before.versionCodeDiff.old)
      assertEquals(123L, before.versionCodeDiff.new)
      val output = ByteArrayOutputStream()
      assertEquals(202, archive.backup(output))
      repository.retainLatestSnapshots(0)
      assertTrue(dao.getSnapshots().isEmpty())
      val existing = TimeStampItem(12, null, "local properties")
      dao.insert(existing)
      val local = item.copy(packageName = "local.only", timeStamp = 12)
      dao.insertSnapshots(listOf(local))
      suspend fun assertOriginalState() {
        assertEquals(mapOf(12L to 1), repository.getSnapshotCountsByTimestamp())
        assertEquals(local.packageName, dao.getSnapshots().single().packageName)
        assertEquals(listOf(existing), dao.getTimeStamps())
        captureBaseline.capture(12) { previous -> assertNull(previous) }
      }

      captureBaseline.capture(12) {}
      val bytes = output.toByteArray()
      val truncated = runCatching { archive.restore(bytes.copyOf(bytes.size - 1).inputStream()) }
      assertTrue(truncated.exceptionOrNull() is EOFException)
      assertOriginalState()

      val interrupted = object : ByteArrayInputStream(bytes) {
        override fun close() {
          throw IOException("Provider interrupted")
        }
      }
      val closeFailure = runCatching { archive.restore(interrupted) }.exceptionOrNull()
      assertEquals("Provider interrupted", closeFailure?.message)
      assertOriginalState()

      suspend fun execute(sql: String) = database.useWriterConnection { connection ->
        connection.usePrepared(sql) { it.step() }
      }
      execute(
        "CREATE TRIGGER reject_restore BEFORE INSERT ON snapshot_table " +
          "WHEN (SELECT count(*) FROM snapshot_table) >= 201 " +
          "BEGIN SELECT RAISE(ABORT, 'restore batch rejected'); END"
      )
      val rejected = runCatching { archive.restore(bytes.inputStream()) }
      val failure = rejected.exceptionOrNull().toString()
      assertTrue(failure, failure.contains("restore batch rejected"))
      assertOriginalState()
      execute("DROP TRIGGER reject_restore")

      execute(
        "CREATE TRIGGER reject_timestamp BEFORE UPDATE ON timestamp_table " +
          "BEGIN SELECT RAISE(ABORT, 'timestamp rejected'); END"
      )
      val metadataFailure = runCatching { archive.restore(bytes.inputStream()) }.exceptionOrNull().toString()
      assertTrue(metadataFailure, metadataFailure.contains("timestamp rejected"))
      assertOriginalState()
      execute("DROP TRIGGER reject_timestamp")

      repeat(2) {
        val result = archive.restore(bytes.inputStream())
        assertEquals(123L, result.latestTimeStamp)
        assertEquals(mapOf(12L to 102, 123L to 101), repository.getSnapshotCountsByTimestamp())
        assertEquals(existing.systemProps, dao.getTimeStamp(12)?.systemProps)
        assertEquals(before, compare())
      }
    } finally {
      database.close()
      baseline.delete()
    }
  }

  @Test
  fun oversizedRowsKeepSummaryFallbackAndEmptySelectionSkipsDao() = runBlocking {
    var reads = 0
    val dao = Proxy.newProxyInstance(LCDao::class.java.classLoader, arrayOf(LCDao::class.java)) { _, method, args ->
      when (method.name) {
        "getSnapshotsCountFlow" -> flowOf(1)

        "getSnapshots", "getSnapshot" -> {
          reads++
          throw SQLiteBlobTooBigException()
        }

        "getSnapshotSummaries" -> listOf(summary)

        "getSnapshotSummary" -> if (args!![1] == summary.packageName) summary else null

        else -> error("Unexpected DAO call: ${method.name}")
      }
    } as LCDao
    val repository = LocalSnapshotRepository(dao, selection)
    assertTrue(repository.getSnapshots(12, emptyList()).isEmpty())
    assertEquals(0, reads)
    assertEquals(listOf(summary.toSnapshotItem()), repository.getSnapshots(12))
    assertEquals(summary.toSnapshotItem(), repository.getSnapshot(12, summary.packageName))
    assertEquals(
      listOf(summary.toSnapshotItem()),
      repository.getSnapshots(12, listOf(summary.packageName, "missing"))
    )
  }

  @Test
  fun deleteAndRetainUseTimestampBoundariesWithoutReadingLargeRows() = runBlocking {
    val database = Room.inMemoryDatabaseBuilder(
      InstrumentationRegistry.getInstrumentation().targetContext,
      LCDatabase::class.java
    ).build()
    try {
      val dao = database.lcDao()
      val repository = LocalSnapshotRepository(dao, selection)
      for (timestamp in listOf(12L, 123L, 1234L)) {
        dao.insert(TimeStampItem(timestamp, null, null))
        dao.insert(summary.toSnapshotItem().copy(id = null, timeStamp = timestamp, nativeLibs = "x".repeat(3 * 1024 * 1024)))
      }
      assertEquals(1, repository.currentSnapshotCount.first())
      repository.deleteSnapshotsAndTimeStamp(12)
      assertEquals(0, repository.currentSnapshotCount.first())
      assertNull(repository.getTimeStamp(12))
      assertEquals(mapOf(123L to 1, 1234L to 1), repository.getSnapshotCountsByTimestamp())
      repository.deleteSnapshotsAndTimeStamp(12)
      repository.retainLatestSnapshots(1)
      assertEquals(listOf(1234L), repository.getTimeStamps().map { it.timestamp })
      assertEquals(mapOf(1234L to 1), repository.getSnapshotCountsByTimestamp())
      repository.retainLatestSnapshots(0)
      assertTrue(repository.getTimeStamps().isEmpty())
      assertTrue(repository.getSnapshotCountsByTimestamp().isEmpty())
    } finally {
      database.close()
    }
  }
}
