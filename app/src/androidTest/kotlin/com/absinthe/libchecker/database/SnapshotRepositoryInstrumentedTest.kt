package com.absinthe.libchecker.database

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteBlobTooBigException
import android.database.sqlite.SQLiteDatabase
import android.system.Os
import android.system.OsConstants
import androidx.room3.Room
import androidx.room3.RoomRawQuery
import androidx.room3.useWriterConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.snapshot.FileSnapshotCaptureStage
import com.absinthe.libchecker.data.snapshot.GlobalSnapshotSelectionRepository
import com.absinthe.libchecker.data.snapshot.GlobalSnapshotSettingsRepository
import com.absinthe.libchecker.data.snapshot.LocalSnapshotRepository
import com.absinthe.libchecker.data.snapshot.ProtoSnapshotArchiveCodec
import com.absinthe.libchecker.data.snapshot.RoomSnapshotHistoryReader
import com.absinthe.libchecker.database.entity.SnapshotDiffStoringItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.SnapshotPublication
import com.absinthe.libchecker.database.entity.SnapshotSummaryItem
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotUpdateInterval
import com.absinthe.libchecker.domain.snapshot.backup.archive.SnapshotArchiveUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonKey
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemsUseCase
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureBaseline
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureStage
import com.absinthe.libchecker.domain.snapshot.model.SnapshotTimestampCount
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelectionRepository
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotRepresentativeApps
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotUpdatedApp
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.ComputeSnapshotContributionsUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.RefreshSnapshotRepresentativeAppsUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.SelectSnapshotRepresentativeAppsUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.UpdateSnapshotAutoRemoveThresholdUseCase
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.lang.reflect.Proxy
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.concurrent.thread
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toKotlinLocalDate
import org.junit.Assert.assertArrayEquals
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
  fun wideDiffDoesNotEvictHealthyRowsAndOfflineRemovalsArePruned() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val db = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val dao = db.lcDao()
      val healthy = SnapshotDiffStoringItem("small", 1, false, "{}", "key")
      val wide = healthy.copy(packageName = "wide", diffContent = "[" + "\"📦数据\",".repeat(300_000) + "null]")
      val dead = (1..1100).map { healthy.copy(packageName = "removed.$it", inputKey = "") }
      dao.insertSnapshotDiffs(listOf(wide, healthy) + dead)
      val partial = dao.getSnapshotDiffs(listOf("small") + dead.map { it.packageName })
      assertEquals(listOf(healthy), partial)
      val loaded = dao.getSnapshotDiffs(listOf("small", "wide") + dead.map { it.packageName }).associateBy { it.packageName }
      assertEquals(setOf("small", "wide"), loaded.keys)
      assertEquals(healthy, loaded["small"])
      assertTrue(wide == loaded["wide"])
      assertTrue(wide == dao.getSnapshotDiff("wide"))
      dao.publishSnapshotDiffs(emptyList(), setOf(wide.packageName, healthy.packageName))
      assertEquals(setOf("wide", "small"), dao.getDiffPackageNames().toSet())
    } finally {
      db.close()
    }
  }

  @Test
  fun backupRestorePreservesComparisonAcrossBatchesAndRepeatedImports() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    val baseline = File.createTempFile("archive", ".baseline", context.cacheDir)
    try {
      val dao = database.lcDao()
      val repository = LocalSnapshotRepository(dao)
      val captureBaseline = SnapshotCaptureBaseline(baseline)
      val selected = SnapshotSelection(selection)
      var onPage: (() -> Unit)? = null
      val archive = SnapshotArchiveUseCase(
        repository,
        ProtoSnapshotArchiveCodec(),
        RefreshSnapshotRepresentativeAppsUseCase(repository, SelectSnapshotRepresentativeAppsUseCase()),
        captureBaseline,
        selected
      ) {
        val stage = FileSnapshotCaptureStage(File.createTempFile("archive", ".stage", context.cacheDir))
        object : SnapshotCaptureStage by stage {
          override fun append(items: List<SnapshotItem>) {
            stage.append(items)
            onPage?.invoke()
          }
        }
      }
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
      SnapshotWrites.exclusive {
        launch(start = CoroutineStart.UNDISPATCHED) {
          archive.backup { error("Cancelled export must never open or truncate the destination") }
        }.cancelAndJoin()
      }

      fun checkProviderAccess() = runBlocking {
        withTimeout(2000) { SnapshotWrites.exclusive {} }
      }
      var destinationClosed = false
      val output = object : ByteArrayOutputStream() {
        override fun close() {
          destinationClosed = true
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
          checkProviderAccess()
          super.write(bytes, offset, length)
        }
      }
      val exported = archive.backup {
        checkProviderAccess()
        output
      }
      assertEquals(202, exported)
      assertTrue(destinationClosed)
      // Cancel from the provider after its first write, when the old document is already truncated.
      val replaced = ByteArrayOutputStream()
      var committedCount: Int? = null
      launch {
        val caller = this
        committedCount = archive.backup {
          object : OutputStream() {
            override fun write(value: Int) = replaced.write(value)
            override fun write(bytes: ByteArray, offset: Int, length: Int) {
              replaced.write(bytes, offset, length)
              caller.cancel()
            }
          }
        }
      }.join()
      assertEquals(exported, committedCount)
      assertArrayEquals(output.toByteArray(), replaced.toByteArray())
      // A prune queued after the first page must see the completed archive.
      lateinit var prune: Job
      onPage = {
        onPage = null
        prune = launch(start = CoroutineStart.UNDISPATCHED) {
          SnapshotWrites.exclusive { repository.retainLatestSnapshots(0) }
        }
      }
      val concurrentExport = ByteArrayOutputStream()
      assertEquals(exported, archive.backup { concurrentExport })
      prune.join()
      assertArrayEquals(output.toByteArray(), concurrentExport.toByteArray())
      assertTrue(dao.getSnapshots().isEmpty())
      val existing = TimeStampItem(12, null, "local properties")
      dao.insert(existing)
      val local = item.copy(packageName = "local.only", timeStamp = 12)
      dao.insertSnapshots(listOf(local))
      suspend fun assertOriginalState(expectedBaseline: Long? = null) {
        assertEquals(mapOf(12L to 1), repository.getSnapshotCountsByTimestamp())
        assertEquals(local.packageName, dao.getSnapshots().single().packageName)
        assertEquals(listOf(existing), dao.getTimeStamps())
        captureBaseline.capture(12) { previous -> assertEquals(expectedBaseline, previous) }
      }

      captureBaseline.capture(12) {}
      val bytes = output.toByteArray()
      val revision = SnapshotWrites.target(12)
      val empty = runCatching { archive.restore(byteArrayOf().inputStream()) }
      assertTrue(empty.exceptionOrNull() is IllegalArgumentException)
      assertTrue(SnapshotWrites.isCurrent(revision, 12))
      assertEquals(12L, selected.getCurrentTimestamp())
      assertOriginalState(expectedBaseline = 12L)
      val blankName = ByteArrayOutputStream().also { ProtoSnapshotArchiveCodec().write(item.copy(packageName = " "), it) }
      for (invalid in listOf(byteArrayOf(0), blankName.toByteArray())) {
        assertTrue(runCatching { archive.restore((bytes + invalid).inputStream()) }.exceptionOrNull() is IllegalArgumentException)
        assertOriginalState(expectedBaseline = 12L)
      }
      val truncated = runCatching { archive.restore(bytes.copyOf(bytes.size - 1).inputStream()) }
      assertTrue(truncated.exceptionOrNull() is EOFException)
      assertOriginalState(expectedBaseline = 12L)

      val interrupted = object : ByteArrayInputStream(bytes) {
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
          checkProviderAccess()
          return super.read(buffer, offset, length)
        }

        override fun close() {
          throw IOException("Provider interrupted")
        }
      }
      val closeFailure = runCatching { archive.restore(interrupted) }.exceptionOrNull()
      assertEquals("Provider interrupted", closeFailure?.message)
      assertOriginalState(expectedBaseline = 12L)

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
        "CREATE TRIGGER reject_timestamp BEFORE UPDATE OF topApps ON timestamp_table WHEN NEW.timestamp = 123 " +
          "BEGIN SELECT RAISE(ABORT, 'timestamp rejected'); END"
      )
      val metadataFailure = runCatching { archive.restore(bytes.inputStream()) }.exceptionOrNull().toString()
      assertTrue(metadataFailure, metadataFailure.contains("timestamp rejected"))
      assertOriginalState()
      execute("DROP TRIGGER reject_timestamp")

      // An unrelated legacy snapshot may contain duplicate identities with different evidence.
      val unrelated = item.copy(timeStamp = 9, packageName = "other")
      dao.insert(TimeStampItem(9, SnapshotRepresentativeApps.encode(listOf("other")), null))
      dao.insertSnapshots(listOf(unrelated, unrelated.copy(activities = "[\"other.Main\"]")))
      val untouched = dao.getSnapshots(9)
      val counts = Channel<Int>(Channel.UNLIMITED)
      val observer = launch {
        selected.observeTarget(repository).collect { counts.send(it.count) }
      }
      try {
        assertEquals(1, withTimeout(5_000) { counts.receive() })
        repeat(2) {
          val result = archive.restore(bytes.inputStream())
          assertEquals(123L, result.latestTimeStamp)
          withTimeout(5_000) {
            do {
              val count = counts.receive()
            } while (count != 101)
          }
          assertEquals(mapOf(9L to 2, 12L to 102, 123L to 101), repository.getSnapshotCountsByTimestamp())
          assertEquals(untouched, dao.getSnapshots(9))
          assertEquals(existing.systemProps, dao.getTimeStamp(12)?.systemProps)
          assertEquals(before, compare())
        }
      } finally {
        observer.cancelAndJoin()
      }
    } finally {
      database.close()
      baseline.delete()
    }
  }

  @Test
  fun archiveDeduplicationKeepsLocalRowsAcrossTimestampBatches() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val dao = database.lcDao()
      val repository = LocalSnapshotRepository(dao)
      val row = summary.toSnapshotItem().copy(id = null)
      // Binding every timestamp twice in one statement would exceed the legacy 999-variable limit.
      val timestamps = (1L..501L).toSet()
      val original = timestamps.map { row.copy(timeStamp = it, label = "local.$it") }
      dao.insertSnapshots(original)
      val stored = dao.getSnapshots().associateBy { it.timeStamp }
      repeat(2) {
        dao.snapshotTransaction {
          dao.insertSnapshots(original.map { it.copy(label = "imported") })
          dao.insertSnapshots(original.map { it.copy(versionCode = 2) })
          repository.deleteDuplicateSnapshotItems(timestamps)
        }
        val groups = dao.getSnapshots().groupBy { it.timeStamp }
        assertEquals(timestamps, groups.keys)
        for ((timestamp, rows) in groups) {
          assertEquals(2, rows.size)
          assertEquals(stored.getValue(timestamp), rows.single { it.versionCode == 1L })
          assertEquals(2L, rows.single { it.versionCode != 1L }.versionCode)
        }
      }
    } finally {
      database.close()
    }
  }

  @Test
  fun failedPreferenceCommitKeepsReceiptAndRetriesWithoutOverwritingManualSelection() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    val name = "snapshot-selection-retry-test"
    val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    val attempts = mutableListOf<Map<String, *>>()
    val failing = object : SharedPreferences by prefs {
      override fun edit(): SharedPreferences.Editor {
        val editor = prefs.edit()
        return object : SharedPreferences.Editor by editor {
          override fun commit(): Boolean {
            check(editor.commit())
            attempts.add(prefs.all)
            return attempts.size > 1
          }
        }
      }
    }
    try {
      val dao = database.lcDao()
      val repository = LocalSnapshotRepository(dao)
      val selected = SnapshotSelection(GlobalSnapshotSelectionRepository(failing))
      dao.insert(TimeStampItem(12, null, null))
      dao.insert(TimeStampItem(13, null, null))
      val receipt = SnapshotPublication("retry", 13)
      dao.recordPublication(receipt)
      assertEquals(13L, selected.observeTarget(repository).first().timestamp)
      assertEquals(receipt, dao.pendingPublication())
      selected.setCurrentTimestamp(12)
      val beforeRetry = prefs.all
      repository.recoverSelection(selected)
      assertEquals(2, attempts.size)
      assertTrue(beforeRetry != prefs.all)
      assertEquals(12L, selected.getCurrentTimestamp())
      assertNull(dao.pendingPublication())
    } finally {
      database.close()
      context.deleteSharedPreferences(name)
    }
  }

  @Test
  fun publicationRollsBackRowsMetadataAndPruningAndRecoversCommittedSelection() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    val file = File.createTempFile("capture", ".stage", context.cacheDir)
    try {
      val dao = database.lcDao()
      val repository = LocalSnapshotRepository(dao)
      val selected = SnapshotSelection(selection)
      val original = TimeStampItem(12, null, null)
      dao.insert(original)
      dao.insert(summary.toSnapshotItem().copy(id = null))
      database.useWriterConnection { connection ->
        connection.usePrepared(
          "CREATE TRIGGER reject_delete BEFORE DELETE ON timestamp_table BEGIN SELECT RAISE(ABORT, 'delete rejected'); END"
        ) { it.step() }
      }
      assertTrue(runCatching { repository.deleteSnapshotsAndTimeStamp(12) }.isFailure)
      val settings = object : SnapshotSettingsRepository by GlobalSnapshotSettingsRepository() {
        override var autoRemoveThreshold = -1
      }
      val retention = UpdateSnapshotAutoRemoveThresholdUseCase(settings, repository, selected)
      dao.insert(TimeStampItem(14, null, null))
      assertTrue(runCatching { retention.enableAndRetainLatest(1) }.isFailure)
      assertEquals(-1, settings.autoRemoveThreshold)
      assertEquals(12L, dao.getSnapshots().single().timeStamp)
      database.useWriterConnection { connection ->
        connection.usePrepared("DROP TRIGGER reject_delete") { it.step() }
      }
      repository.deleteSnapshotsAndTimeStamp(14)
      val newer = TimeStampItem(13, "[]", null)
      val row = summary.toSnapshotItem().copy(id = null, timeStamp = 13)
      // Opening the next stage discards an interrupted owner's bytes.
      file.writeText("interrupted")
      FileSnapshotCaptureStage(file).use { stage ->
        stage.append(listOf(row))
        assertTrue(!file.exists())
        assertTrue(dao.getSnapshots(13).isEmpty())
        val aborted = runCatching {
          repository.publish(selected) {
            stage.publish(1, repository::insertSnapshots)
            dao.insert(newer)
            repository.retainLatestSnapshots(1, keep = 13)
            error("Interrupted after pruning")
          }
        }
        assertEquals("Interrupted after pruning", aborted.exceptionOrNull()?.message)
      }
      assertTrue(!file.exists())
      assertEquals(listOf(original), dao.getTimeStamps())
      assertEquals(12L, dao.getSnapshots().single().timeStamp)
      assertEquals(12L, selected.getCurrentTimestamp())
      assertNull(dao.pendingPublication())

      // Simulate process death between the database commit and preference acknowledgement.
      dao.snapshotTransaction {
        dao.insert(newer)
        dao.insert(row)
        dao.recordPublication(SnapshotPublication("receipt", 13))
      }
      val restarted = SnapshotSelection(selection)
      assertEquals(13L, restarted.observeTarget(repository).first().timestamp)
      assertEquals(13L, selection.currentTimestamp)
      assertNull(dao.pendingPublication())
      restarted.setCurrentTimestamp(12)
      repository.recoverSelection(restarted)
      assertEquals(12L, selection.currentTimestamp)
      // A clock rollback may place the just-published node before an older capture.
      repository.retainLatestSnapshots(1, keep = 12)
      assertEquals(listOf(original), dao.getTimeStamps())
      assertEquals(12L, dao.getSnapshots().single().timeStamp)
    } finally {
      file.delete()
      database.close()
    }
  }

  @Test
  fun largeArchiveRepresentativeBackfill() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val name = "representatives-${Uuid.random()}.db"
    val database = LCDatabase.openDatabase(name)
    try {
      val dao = database.lcDao()
      val repository = LocalSnapshotRepository(dao)
      val row = summary.toSnapshotItem().copy(id = null)
      val packages = List(500) { "app." + it.toString().padStart(3, '0') }
      val nodes = List(100) { TimeStampItem(it + 1L, null, null) }
      dao.snapshotTransaction {
        for ((index, node) in nodes.withIndex()) {
          dao.insert(node)
          dao.insertSnapshots(
            packages.mapIndexed { app, name ->
              row.copy(packageName = name, timeStamp = node.timestamp, versionCode = if (app <= index) 2L else 1L)
            }
          )
        }
      }

      val queries = mutableListOf<Long>()
      val measured = object : SnapshotRepository by repository {
        override suspend fun getSnapshotSummaries(timestamp: Long): List<SnapshotItem> {
          queries.add(timestamp)
          return repository.getSnapshotSummaries(timestamp)
        }
      }
      val refresh = RefreshSnapshotRepresentativeAppsUseCase(measured, SelectSnapshotRepresentativeAppsUseCase())
      val statm = File("/proc/self/statm")
      val pageSize = Os.sysconf(OsConstants._SC_PAGESIZE)
      val runtime = Runtime.getRuntime()
      fun rssBytes() = statm.readText().substringAfter(' ').substringBefore(' ').toLong() * pageSize
      fun heapBytes() = runtime.totalMemory() - runtime.freeMemory()
      runtime.gc()
      val startHeap = heapBytes()
      val startRss = rssBytes()
      var peakHeap = startHeap
      var peakRss = startRss
      var samples = 0
      val sampler = thread(name = "snapshot-backfill-sampler") {
        try {
          while (!Thread.currentThread().isInterrupted) {
            peakHeap = maxOf(peakHeap, heapBytes())
            peakRss = maxOf(peakRss, rssBytes())
            samples++
            Thread.sleep(5)
          }
        } catch (_: InterruptedException) {
          // The measured Room transaction has ended.
        }
      }
      try {
        dao.snapshotTransaction { refresh(nodes) }
      } finally {
        sampler.interrupt()
        sampler.join()
      }
      assertTrue(samples > 0)
      assertEquals(nodes.map { it.timestamp }, queries)
      println("BACKFILL_SAMPLE snapshots=${nodes.size} apps=${packages.size} queries=${queries.size} samples=$samples heapBeforeBytes=$startHeap heapPeakBytes=$peakHeap rssBeforeBytes=$startRss rssPeakBytes=$peakRss")
      val published = repository.getTimeStamps()
      for (node in published) {
        val index = node.timestamp.toInt() - 1
        val expected = if (index == 0) packages.take(12) else listOf(packages[index])
        assertEquals(expected, SnapshotRepresentativeApps.decode(node.topApps))
      }
      assertEquals(nodes.map { it.timestamp }.reversed(), published.map { it.timestamp })
      queries.clear()
      assertEquals(published, refresh(published))
      assertTrue(queries.isEmpty())

      // Two consecutive legacy nodes and an isolated one need only five distinct summary queries.
      val missing = setOf(3L, 4L, 10L)
      for (node in published.filter { it.timestamp in missing }) {
        dao.updateRepresentativeApps(node.timestamp, node.topApps, null)
      }
      assertEquals(published, refresh(repository.getTimeStamps()))
      assertEquals(listOf(2L, 3L, 4L, 9L, 10L), queries)
      assertEquals(published, repository.getTimeStamps())
    } finally {
      database.close()
      context.deleteDatabase(name)
    }
  }

  @Test
  fun contributionWallReadsOnlyUpdatesInsideEachSnapshotInterval() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val name = "contributions-${Uuid.random()}.db"
    val database = LCDatabase.openDatabase(name)
    try {
      val dao = database.lcDao()
      val row = summary.toSnapshotItem().copy(id = null)
      val start = LocalDate.now(ZoneOffset.UTC).minusDays(99)
      val nodes = List(100) {
        TimeStampItem(start.plusDays(it.toLong()).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli(), null, null)
      }
      dao.snapshotTransaction {
        for ((index, node) in nodes.withIndex()) {
          val previous = nodes.getOrNull(index - 1)?.timestamp ?: 0L
          dao.insert(node)
          dao.insertSnapshots(
            List(500) { app ->
              val updated = if (app < 3) node.timestamp else previous
              val label = if (index == 1 && app == 1) "x".repeat(256 * 1024) else "Example"
              row.copy(packageName = "app.$app", timeStamp = node.timestamp, lastUpdatedTime = updated, label = label)
            }
          )
        }
      }

      var returned = 0
      var queries = 0
      var sql = ""
      val measured = object : LCDao by dao {
        override suspend fun getSnapshotUpdatedApps(query: RoomRawQuery): List<SnapshotUpdatedApp> {
          queries++
          if (query.sql.length > sql.length) sql = query.sql
          return dao.getSnapshotUpdatedApps(query).also { returned += it.size }
        }
      }
      val batched = LocalSnapshotRepository(measured)
      // Same projections, order and aggregation; isolate query count from other changes.
      val individual = object : SnapshotRepository by batched {
        override suspend fun getSnapshotUpdatedApps(intervals: List<SnapshotUpdateInterval>) = intervals.flatMap { batched.getSnapshotUpdatedApps(listOf(it)) }
      }
      val zone = TimeZone.UTC
      suspend fun sample(batch: Boolean, run: Int) {
        val compute = ComputeSnapshotContributionsUseCase(if (batch) batched else individual)
        returned = 0
        queries = 0
        val before = System.nanoTime()
        val data = compute(nodes, zone)
        val millis = (System.nanoTime() - before) / 1e6
        val line = "WALL_SAMPLE run=$run batched=$batch rows=$returned queries=$queries ms=$millis"
        InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply { putString("stream", "$line\n") })
        assertEquals(300, data.totalUpdates)
        nodes.forEachIndexed { index, node ->
          val day = data.days.getValue(start.plusDays(index.toLong()).toKotlinLocalDate())
          assertEquals(listOf("app.0", "app.1", "app.2"), day.updatedApps.map { it.packageName })
          assertEquals(if (index == 1) "app.1" else "Example", day.updatedApps[1].label)
          assertTrue(day.updatedApps.all { it.currentSnapshotTimestamp == node.timestamp && it.previousSnapshotTimestamp == nodes.getOrNull(index - 1)?.timestamp })
        }
        assertEquals(if (batch) 1 else nodes.size, queries)
        assertEquals(300, returned)
      }
      for (pair in 0..6) {
        sample(pair % 2 == 0, pair)
        sample(pair % 2 != 0, pair)
      }
      SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
        db.rawQuery("EXPLAIN QUERY PLAN $sql", Array(3 * nodes.size) { "1" }).use { cursor ->
          val plan = buildList { while (cursor.moveToNext()) add(cursor.getString(3)) }
          assertTrue(plan.toString(), plan.any { "index_snapshot_table_timeStamp_packageName" in it && "timeStamp=?" in it })
        }
      }
    } finally {
      database.close()
      context.deleteDatabase(name)
    }
  }

  @Test
  fun historyPageUsesTimestampIndexAndStaysConsistentDuringReplacement() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val name = "snapshot-page-${Uuid.random()}.db"
    val database = LCDatabase.openDatabase(name)
    try {
      val dao = database.lcDao()
      val reader = RoomSnapshotHistoryReader(database)
      val row = summary.toSnapshotItem().copy(id = null)
      suspend fun replace(size: Int) = dao.snapshotTransaction {
        dao.retainLatest(0, keep = null)
        for (i in 1..size) {
          dao.insert(TimeStampItem(i.toLong(), null, null))
          dao.insert(row.copy(timeStamp = i.toLong()))
        }
      }
      replace(8)
      val writer = launch {
        repeat(40) { replace(if (it % 2 == 0) 1 else 8) }
      }
      repeat(80) {
        val page = reader.page(offset = 1, limit = 1)
        when (page.total) {
          1 -> assertTrue(page.timestamps.isEmpty())
          8 -> assertEquals(listOf(SnapshotTimestampCount(7, 1)), page.timestamps)
          else -> error("Observed a partial snapshot replacement: ${page.total}")
        }
      }
      writer.join()

      // AndroidSQLiteDriver classifies EXPLAIN as a non-query; inspect the actual Room file via rawQuery.
      SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
        db.rawQuery("EXPLAIN QUERY PLAN $SNAPSHOT_TIMESTAMP_PAGE_QUERY", arrayOf("1", "1")).use { cursor ->
          val plan = buildList { while (cursor.moveToNext()) add(cursor.getString(3)) }
          assertTrue(plan.toString(), plan.any { "index_snapshot_table_timeStamp_packageName" in it && "timeStamp=?" in it })
        }
        // Match Room's collection expansion for both the delete and the grouped subquery.
        val dedup = SNAPSHOT_ARCHIVE_DEDUP_QUERY.replace(":timestamps", "?, ?")
        db.rawQuery("EXPLAIN QUERY PLAN $dedup", arrayOf("1", "2", "1", "2")).use { cursor ->
          val plan = buildList { while (cursor.moveToNext()) add(cursor.getString(3)) }
          assertEquals(plan.toString(), 2, plan.count { "index_snapshot_table_timeStamp_packageName" in it && "timeStamp=?" in it })
        }
      }
    } finally {
      database.close()
      context.deleteDatabase(name)
    }
  }

  @Test
  fun archivePagesPreserveDuplicateNamesAndWideIdsAcrossBoundaries() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val dao = database.lcDao()
      val repository = LocalSnapshotRepository(dao)
      val original = summary.toSnapshotItem().copy(id = null)
      val names = listOf("z", "", "a")
      val rows = List(192) { index -> original.copy(packageName = names[index % names.size], versionCode = index.toLong()) }
        .toMutableList()
      // Put a tie across the page boundary, with row IDs outside the SnapshotItem Int range.
      rows[0] = rows[0].copy(packageName = "")
      dao.insertSnapshots(rows)
      database.useWriterConnection { connection ->
        connection.usePrepared("UPDATE snapshot_table SET id = id + 4294967296") { it.step() }
      }
      val pages = mutableListOf<Int>()
      val versions = mutableListOf<Long>()
      repository.forEachArchivePage(12) { page ->
        pages += page.size
        versions += page.map { it.versionCode }
      }
      assertTrue(pages.size > 1)
      assertEquals(rows.sortedBy { it.packageName }.map { it.versionCode }, versions)
      repository.forEachArchivePage(13) { error("Empty snapshot returned a page") }

      var pageCount = 0
      val reading = launch {
        val reader = coroutineContext[Job]!!
        repository.forEachArchivePage(12) {
          pageCount++
          reader.cancel()
        }
      }
      reading.join()
      assertTrue(reading.isCancelled)
      assertEquals(1, pageCount)
    } finally {
      database.close()
    }
  }

  @Test
  fun oversizedRowsKeepSummaryFallbackAndEmptySelectionSkipsDao() = runBlocking {
    var reads = 0
    val dao = Proxy.newProxyInstance(LCDao::class.java.classLoader, arrayOf(LCDao::class.java)) { _, method, args ->
      when (method.name) {
        "getSnapshots", "getSnapshot", "getSnapshotsByIds", "firstArchivePage" -> {
          reads++
          throw SQLiteBlobTooBigException()
        }

        "getComparisonKeys" -> listOf(SnapshotComparisonKey(1, summary.packageName, 1, 1, false, 123))

        "snapshotTransaction" -> {
          @Suppress("UNCHECKED_CAST")
          runBlocking { (args!![0] as suspend () -> Unit)() }
        }

        "getSnapshotId" -> if (args!![1] == summary.packageName) 1L else null

        "getSnapshotHeader" -> summary.copy(dexInfo = "", resourceInfo = "")

        "getSnapshotTextChunk" -> when (args!![1]) {
          "label" -> summary.label
          "versionName" -> summary.versionName
          "dexInfo" -> summary.dexInfo
          "resourceInfo" -> summary.resourceInfo
          else -> throw SQLiteBlobTooBigException()
        }

        else -> error("Unexpected DAO call: ${method.name}")
      }
    } as LCDao
    val repository = LocalSnapshotRepository(dao)
    assertTrue(repository.getSnapshots(12, emptyList()).isEmpty())
    assertEquals(0, reads)
    assertEquals(listOf(summary.toSnapshotItem()), repository.getSnapshots(12))
    assertTrue(runCatching { repository.forEachArchivePage(12) { error("Oversized input must fail") } }.exceptionOrNull() is SQLiteBlobTooBigException)
    assertEquals(summary.toSnapshotItem(), repository.getSnapshot(12, summary.packageName))
    assertEquals(
      listOf(summary.toSnapshotItem()),
      repository.getSnapshots(12, listOf(summary.packageName, "missing"))
    )
  }

  @Test
  fun selectedTargetFollowsSwitchSameCountRewriteAndRetention() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val database = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val dao = database.lcDao()
      val repository = LocalSnapshotRepository(dao)
      for (timestamp in listOf(12L, 123L)) {
        dao.insert(TimeStampItem(timestamp, null, null))
        dao.insert(summary.toSnapshotItem().copy(id = null, timeStamp = timestamp))
      }
      val selected = SnapshotSelection(selection)
      val updates = Channel<Pair<Long, Long?>>(Channel.UNLIMITED)
      val observer = launch {
        selected.observeTarget(repository).collect { target ->
          updates.send(target.timestamp to dao.getSnapshot(target.timestamp, summary.packageName)?.versionCode)
        }
      }
      suspend fun awaitTarget(timestamp: Long, version: Long?) = withTimeout(5_000) {
        do {
          val observed = updates.receive()
        } while (observed != (timestamp to version))
      }
      try {
        awaitTarget(12, 1)
        selected.setCurrentTimestamp(123)
        awaitTarget(123, 1)
        dao.update(requireNotNull(dao.getSnapshot(123, summary.packageName)).copy(versionCode = 2))
        awaitTarget(123, 2)
        selected.setCurrentTimestamp(12)
        awaitTarget(12, 1)
        repository.retainLatestSnapshots(1)
        awaitTarget(123, 2)
        assertEquals(123L, SnapshotSelection(selection).getCurrentTimestamp())
        repository.deleteSnapshotsAndTimeStamp(123)
        awaitTarget(0, null)
        assertEquals(0L, selection.currentTimestamp)
      } finally {
        observer.cancelAndJoin()
      }
    } finally {
      database.close()
    }
  }

  @Test
  fun deleteAndRetainUseTimestampBoundariesWithoutReadingLargeRows() = runBlocking {
    val database = Room.inMemoryDatabaseBuilder(
      InstrumentationRegistry.getInstrumentation().targetContext,
      LCDatabase::class.java
    ).build()
    try {
      val dao = database.lcDao()
      val repository = LocalSnapshotRepository(dao)
      for (timestamp in listOf(12L, 123L, 1234L)) {
        dao.insert(TimeStampItem(timestamp, null, null))
        dao.insert(summary.toSnapshotItem().copy(id = null, timeStamp = timestamp, nativeLibs = "x".repeat(3 * 1024 * 1024)))
      }
      assertEquals(1, repository.observeTarget(12).first()?.count)
      repository.deleteSnapshotsAndTimeStamp(12)
      assertEquals(1234L, repository.observeTarget(12).first()?.timestamp)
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
