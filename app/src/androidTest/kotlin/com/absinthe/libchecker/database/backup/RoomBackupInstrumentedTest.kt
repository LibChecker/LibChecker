package com.absinthe.libchecker.database.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room3.executeSQL
import androidx.room3.testing.MigrationTestHelper
import androidx.room3.useWriterConnection
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.snapshot.LocalSnapshotDatabaseBackupRestorer
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.database.entity.SnapshotPublication
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupRestoreResult
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupRestorer
import com.absinthe.libchecker.domain.snapshot.backup.repository.StagedSnapshotBackup
import com.absinthe.libchecker.domain.snapshot.backup.usecase.BuildSnapshotRestorePlanUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.RestoreSnapshotDatabaseBackupUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.SnapshotRestorePlan
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureBaseline
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import com.absinthe.libchecker.utils.OsUtils
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomBackupInstrumentedTest {

  private val context: Context
    get() = InstrumentationRegistry.getInstrumentation().targetContext

  private val stagingDirectory get() = File(context.cacheDir, "room-backup-staging")
  private val planner by lazy { BuildSnapshotRestorePlanUseCase(context.contentResolver, stagingDirectory) }

  @Before
  fun setUp() {
    cleanTestFiles()
  }

  @After
  fun tearDown() {
    cleanTestFiles()
  }

  @Test
  fun transferReleasesLocksAndReadsAnIsolatedCopy() = runBlocking {
    val database = LCDatabase.openDatabase(TEST_DATABASE_NAME)
    try {
      database.lcDao().insert(TimeStampItem(12, null, "original"))
      val backup = RoomBackup(context, database, TEST_DATABASE_NAME)
      val exported = File.createTempFile("export-test-", ".sqlite3", context.cacheDir)
      try {
        backup.withBackupCopy { copy ->
          withTimeout(3000) {
            SnapshotWrites.exclusive {
              SnapshotDiffCache.exclusive {
                database.lcDao().insert(TimeStampItem(13, null, "later"))
              }
            }
          }
          exported.outputStream().use { copy.copyTo(it) }
          SQLiteDatabase.openDatabase(exported.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT timestamp FROM timestamp_table", null).use { cursor ->
              assertTrue(cursor.moveToFirst())
              assertEquals(12L, cursor.getLong(0))
              assertFalse(cursor.moveToNext())
            }
          }
        }
      } finally {
        exported.delete()
      }
    } finally {
      database.close()
    }
  }

  @Test
  fun applicationContextExportIsMainSafeAndTruncatesExistingDocument() = runBlocking {
    val database = LCDatabase.openDatabase(TEST_DATABASE_NAME)
    val destination = File.createTempFile("database-export-", ".sqlite3.gz", context.cacheDir)
    try {
      database.lcDao().insert(TimeStampItem(12, null, "exported"))
      destination.writeBytes(ByteArray(2 * 1024 * 1024) { 0x5a })
      val result = withContext(Dispatchers.Main) {
        RoomBackup(context.applicationContext, database, TEST_DATABASE_NAME).backup(Uri.fromFile(destination))
      }
      assertTrue(result.message, result.success)
      assertTrue(destination.length() < context.getDatabasePath(TEST_DATABASE_NAME).length())
      planner.withStagedBackup(Uri.fromFile(destination)) { plan, staged ->
        assertEquals(SnapshotRestorePlan.DatabaseBackup, plan)
        assertTrue(context.getDatabasePath(TEST_DATABASE_NAME).readBytes().contentEquals(staged.file.readBytes()))
      }
      assertEquals(listOf(TimeStampItem(12, null, "exported")), database.lcDao().getTimeStamps())
    } finally {
      database.close()
      destination.delete()
    }
  }

  @Test
  fun failedExportReturnsAnErrorWithoutClosingTheLiveDatabase() = runBlocking {
    val database = LCDatabase.openDatabase(TEST_DATABASE_NAME)
    try {
      val original = TimeStampItem(12, null, "original")
      database.lcDao().insert(original)
      val result = RoomBackup(context.applicationContext, database, TEST_DATABASE_NAME)
        .backup(Uri.parse("content://missing.provider/backup.sqlite3"))
      assertFalse(result.success)
      assertEquals(listOf(original), database.lcDao().getTimeStamps())
      database.lcDao().insert(TimeStampItem(13, null, "still writable"))
    } finally {
      database.close()
    }
  }

  @Test
  fun cancellingBeforeExportAcquiresTheSnapshotLockLeavesDestinationUntouched() = runBlocking {
    val database = LCDatabase.openDatabase(TEST_DATABASE_NAME)
    val destination = File.createTempFile("cancelled-export-", ".sqlite3", context.cacheDir)
    try {
      destination.writeText("existing document")
      database.lcDao().insert(TimeStampItem(12, null, "original"))
      SnapshotWrites.exclusive {
        val export = launch(start = CoroutineStart.UNDISPATCHED) {
          RoomBackup(context, database, TEST_DATABASE_NAME).backup(Uri.fromFile(destination))
          error("Cancelled export unexpectedly completed")
        }
        withTimeout(5000) { export.cancelAndJoin() }
      }
      assertEquals("existing document", destination.readText())
      assertEquals(listOf(TimeStampItem(12, null, "original")), database.lcDao().getTimeStamps())
    } finally {
      database.close()
      destination.delete()
    }
  }

  @Test
  fun approvedReplacementStillPublishesSuccessWhenItsCallerIsCancelled() = runBlocking {
    val source = File.createTempFile("approved-restore-", ".sqlite3", context.cacheDir)
    val baseline = File(context.cacheDir, "cancelled-restore.baseline")
    val entered = CompletableDeferred<File>()
    val release = CompletableDeferred<Unit>()
    val notified = CompletableDeferred<Unit>()
    val restorer = object : SnapshotDatabaseBackupRestorer {
      override suspend fun restore(
        backup: StagedSnapshotBackup,
        commit: suspend (replace: suspend () -> Unit) -> Unit
      ): SnapshotDatabaseBackupRestoreResult {
        commit {
          entered.complete(backup.file)
          release.await()
        }
        return SnapshotDatabaseBackupRestoreResult(true, "success", RoomBackupResult.EXIT_CODE_SUCCESS)
      }
    }
    val restore = RestoreSnapshotDatabaseBackupUseCase(
      restorer,
      SnapshotCaptureBaseline(baseline),
      invalidateApps = {},
      notifyTracks = {},
      reconcileSelection = { notified.complete(Unit) }
    )
    try {
      val job = launch { planner.withStagedBackup(Uri.fromFile(source)) { _, staged -> restore(staged) } }
      val staged = withTimeout(5000) { entered.await() }
      job.cancel()
      release.complete(Unit)
      withTimeout(5000) { job.join() }
      withTimeout(5000) { notified.await() }
      assertFalse(staged.exists())
      assertTrue(source.exists())
    } finally {
      release.complete(Unit)
      source.delete()
      baseline.delete()
    }
  }

  @Test
  fun committedRestoreRefreshesRemainingObserversWhenOneFails() = runBlocking {
    val live = LCDatabase.openDatabase(TEST_DATABASE_NAME)
    val sourceName = "roombackup_refresh_source"
    val baseline = File(context.cacheDir, "refresh-restore.baseline")
    try {
      val replacement = TimeStampItem(20, null, "restored")
      val source = LCDatabase.openDatabase(sourceName)
      try {
        source.lcDao().insert(replacement)
      } finally {
        source.close()
      }
      var tracksChanged = false
      var selected: TimeStampItem? = null
      val restore = RestoreSnapshotDatabaseBackupUseCase(
        LocalSnapshotDatabaseBackupRestorer(RoomBackup(context, live, TEST_DATABASE_NAME)),
        SnapshotCaptureBaseline(baseline),
        invalidateApps = { error("injected refresh failure") },
        notifyTracks = { tracksChanged = true },
        reconcileSelection = { selected = live.lcDao().getTimeStamps().single() }
      )
      val result = planner.withStagedBackup(Uri.fromFile(context.getDatabasePath(sourceName))) { _, staged -> restore(staged) }
      assertTrue(result.message, result.success)
      assertTrue(tracksChanged)
      assertEquals(replacement, selected)
    } finally {
      live.close()
      context.deleteDatabase(sourceName)
      baseline.delete()
    }
  }

  @Test
  fun failedReplacementRollsBackEarlierTablesAndKeepsTheSameDaoWritable() = runBlocking {
    val live = LCDatabase.openDatabase(TEST_DATABASE_NAME)
    val backupName = "roombackup_rollback_source"
    try {
      val original = TimeStampItem(12, null, "original")
      val dao = live.lcDao()
      dao.insert(original)
      dao.recordPublication(SnapshotPublication("original", 12))
      val source = LCDatabase.openDatabase(backupName)
      try {
        source.lcDao().insert(TimeStampItem(13, null, "replacement"))
        source.lcDao().insert(TrackItem("replacement"))
      } finally {
        source.close()
      }
      live.useWriterConnection {
        it.executeSQL("CREATE TRIGGER reject_restore BEFORE INSERT ON track_table BEGIN SELECT RAISE(ABORT, 'injected failure'); END")
      }
      val restorer = LocalSnapshotDatabaseBackupRestorer(RoomBackup(context, live, TEST_DATABASE_NAME))
      val result = restoreCopy(restorer, context.getDatabasePath(backupName))
      assertFalse(result.success)
      assertTrue(result.message, result.message.contains("injected failure"))
      assertEquals(listOf(original), dao.getTimeStamps())
      assertEquals(SnapshotPublication("original", 12), dao.pendingPublication())
      dao.insert(TimeStampItem(14, null, "still writable"))
    } finally {
      live.close()
      context.deleteDatabase(backupName)
    }
  }

  @Test
  fun rejectsDamagedAndUnrelatedDatabasesThenMigratesAndNotifiesExistingCollectors() = runBlocking {
    val live = LCDatabase.openDatabase(TEST_DATABASE_NAME)
    val sourceName = "roombackup_source_test"
    val incompleteName = "roombackup_incomplete_test"
    val baseline = File(context.cacheDir, "restore-test.baseline")
    val damaged = File(context.cacheDir, "damaged.sqlite3")
    var restored = 0
    val restore = RestoreSnapshotDatabaseBackupUseCase(
      LocalSnapshotDatabaseBackupRestorer(RoomBackup(context, live, TEST_DATABASE_NAME)),
      SnapshotCaptureBaseline(baseline),
      invalidateApps = { restored++ },
      notifyTracks = {},
      reconcileSelection = {}
    )
    try {
      val original = TimeStampItem(10, null, "original")
      val replacement = TimeStampItem(20, null, "replacement")
      live.lcDao().insert(original)
      val valid = context.getDatabasePath(sourceName)
      val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        valid,
        AndroidSQLiteDriver(),
        LCDatabase::class
      )
      helper.createDatabase(24).use {
        it.execSQL("INSERT INTO timestamp_table (timestamp, systemProps) VALUES (20, 'replacement')")
      }
      val originalBackup = valid.readBytes()
      damaged.writeBytes(originalBackup.copyOf(128))
      val incomplete = context.getDatabasePath(incompleteName)
      val candidate = LCDatabase.openDatabase(incompleteName)
      try {
        candidate.lcDao().insert(replacement)
      } finally {
        candidate.close()
      }
      suspend fun assertRejected(file: File) {
        val result = planner.withStagedBackup(Uri.fromFile(file)) { _, staged -> restore(staged) }
        assertFalse("${file.name}: ${result.message}", result.success)
        assertEquals(0, restored)
        assertEquals(listOf(original), live.lcDao().getTimeStamps())
        live.lcDao().insert(original)
        assertTrue(stagingDirectory.listFiles().orEmpty().isEmpty())
      }

      // A rejected input must not wait on a live writer or invalidate incremental capture.
      baseline.writeText("keep")
      val rejected = async(start = CoroutineStart.LAZY) { assertRejected(damaged) }
      SnapshotWrites.exclusive {
        SnapshotDiffCache.exclusive {
          withTimeout(5000) { rejected.await() }
        }
      }
      assertEquals("keep", baseline.readText())
      assertRejected(createLegacyPlainSqliteBackup())
      val intact = incomplete.readBytes()
      // Android 14+ supports generated columns hidden from Room's table_info check.
      if (OsUtils.atLeastU()) {
        SQLiteDatabase.openOrCreateDatabase(incomplete, null).use { db ->
          db.execSQL("DROP TABLE track_table")
          db.execSQL(
            "CREATE TABLE track_table(packageName TEXT NOT NULL PRIMARY KEY, rowid INTEGER GENERATED ALWAYS AS (1) VIRTUAL)"
          )
          repeat(65) { db.execSQL("INSERT INTO track_table(packageName) VALUES ('pkg$it')") }
        }
        assertRejected(incomplete)
      }
      val schemaChanges = listOf(
        "DROP INDEX index_snapshot_table_timeStamp_packageName",
        "ALTER TABLE snapshot_table ADD COLUMN unexpected TEXT",
        "DROP TABLE snapshot_table",
        "CREATE VIEW unrelated AS SELECT * FROM timestamp_table",
        "CREATE TRIGGER unrelated AFTER DELETE ON timestamp_table BEGIN DELETE FROM track_table; END"
      )
      for (change in schemaChanges) {
        incomplete.writeBytes(intact)
        SQLiteDatabase.openOrCreateDatabase(incomplete, null).use { it.execSQL(change) }
        assertRejected(incomplete)
      }

      val observing = CompletableDeferred<Unit>()
      val emission = async {
        withTimeout(15000) {
          live.lcDao().observeTimeStamps().first { rows ->
            if (rows == listOf(original)) observing.complete(Unit)
            rows == listOf(replacement)
          }
        }
      }
      observing.await()
      val result = planner.withStagedBackup(Uri.fromFile(valid)) { _, staged ->
        val restoredDatabase = restore(staged)
        // Migration must reuse the exact file inspected before confirmation.
        SQLiteDatabase.openDatabase(staged.file.path, null, SQLiteDatabase.OPEN_READONLY).use {
          assertTrue(it.version > 24)
        }
        restoredDatabase
      }
      assertTrue(result.message, result.success)
      assertEquals(1, restored)
      assertEquals(listOf(replacement), emission.await())
      assertEquals(listOf(replacement), live.lcDao().getTimeStamps())
      assertTrue(originalBackup.contentEquals(valid.readBytes()))
      assertTrue(stagingDirectory.listFiles().orEmpty().isEmpty())
      val reopened = LCDatabase.openDatabase(TEST_DATABASE_NAME)
      try {
        assertEquals(listOf(replacement), reopened.lcDao().getTimeStamps())
      } finally {
        reopened.close()
      }
    } finally {
      live.close()
      context.deleteDatabase(sourceName)
      context.deleteDatabase(incompleteName)
      damaged.delete()
      baseline.delete()
    }
  }

  @Test
  fun stagedRestoreUsesInspectedBytesEvenWhenSourceChanges() = runBlocking {
    val source = File.createTempFile("external-", ".lcss", context.cacheDir)
    val original = "SQLite format 3\u0000original"
    try {
      source.writeText(original)
      val staged = planner.withStagedBackup(Uri.fromFile(source)) { plan, backup ->
        val file = backup.file
        assertEquals(SnapshotRestorePlan.DatabaseBackup, plan)
        source.writeText("different contents")
        assertEquals(original, file.readText())
        file
      }
      assertFalse(staged.exists())
    } finally {
      source.delete()
    }
  }

  @Test
  fun overlappingStagesKeepIndependentFilesAndCleanUpInterruptedTransfers() = runBlocking {
    val source = File.createTempFile("external-", ".lcss", context.cacheDir)
    try {
      source.writeText("archive")
      val abandoned = File(stagingDirectory, "snapshot-input-abandoned")
      check(abandoned.mkdirs())
      File(abandoned, "backup-wal").writeText("abandoned")
      planner.withStagedBackup(Uri.fromFile(source)) { _, first ->
        assertFalse(abandoned.exists())
        val other = planner.withStagedBackup(Uri.fromFile(source)) { _, second ->
          File(second.file.parentFile, "backup.lck").writeText("lock")
          second.file
        }
        assertFalse(other.exists())
        assertEquals("archive", first.file.readText())
      }
      val missing = Uri.fromFile(File(stagingDirectory, "missing"))
      val failed = runCatching { planner.withStagedBackup(missing) { _, _ -> error("Unexpected transfer") } }
      assertTrue(failed.exceptionOrNull() is java.io.FileNotFoundException)
      assertTrue(stagingDirectory.listFiles().orEmpty().isEmpty())
    } finally {
      source.delete()
    }
  }

  @Test
  fun restoreUsesDocumentPathInsteadOfQueryOrFragment() = runBlocking {
    val database = Uri.parse("content://missing.provider/backup.SQLITE3?download=1#copy")
    val archive = Uri.parse("content://missing.provider/backup.lcss?name=other.sqlite3")

    assertTrue(planner.shouldRestoreFromLaunchUri(database))
    assertTrue(planner.shouldRestoreFromLaunchUri(archive))
    assertTrue(planner.shouldRestoreFromLaunchUri(Uri.parse("content://provider/name.lcss.gz")))
    assertTrue(planner.shouldRestoreFromLaunchUri(Uri.parse("content://provider/name.SQLITE3.GZ")))
    assertFalse(planner.shouldRestoreFromLaunchUri(Uri.parse("content://provider/name.gz?name=test.lcss.gz")))
  }

  @Test
  fun repeatedRestoreCopiesLargeRowsAndSequenceWithoutImportingPublication() = runBlocking {
    val live = LCDatabase.openDatabase(TEST_DATABASE_NAME)
    val backupName = "roombackup_large_source"
    try {
      val items = (100..230).map { LCItem("pkg.$it", "App $it", "1", 1, 0, 0, false, 0, it, 35, 0) }
      val source = LCDatabase.openDatabase(backupName)
      try {
        source.lcDao().insert(items)
        source.lcDao().recordPublication(SnapshotPublication("foreign", 1))
        source.lcDao().insert(TrackItem("tracked"))
        source.useWriterConnection { writer ->
          writer.executeSQL(
            """
            INSERT INTO snapshot_table (
              id, packageName, timeStamp, label, versionName, versionCode, installedTime, lastUpdatedTime,
              isSystem, abi, targetApi, nativeLibs, services, activities, receivers, providers, permissions,
              metadata, packageSize, compileSdk, minSdk
            ) VALUES (7, 'large', 1, 'label', '1', 1, 0, 0, 0, 0, 0, hex(zeroblob(1600000)),
              '[]', '[]', '[]', '[]', '[]', '[]', 0, 0, 0)
            """.trimIndent()
          )
          writer.executeSQL("UPDATE sqlite_sequence SET seq = 99 WHERE name = 'snapshot_table'")
        }
      } finally {
        source.close()
      }
      val dao = live.lcDao()
      val restorer = LocalSnapshotDatabaseBackupRestorer(RoomBackup(context, live, TEST_DATABASE_NAME))
      repeat(2) {
        dao.recordPublication(SnapshotPublication("local", 2))
        val result = restoreCopy(restorer, context.getDatabasePath(backupName))
        assertTrue(result.message, result.success)
        assertEquals(items, dao.getItems())
        assertEquals(null, dao.pendingPublication())
        assertEquals(listOf(TrackItem("tracked")), dao.getTrackItems())
        live.useWriterConnection { writer ->
          writer.usePrepared("SELECT id, length(nativeLibs) FROM snapshot_table") {
            assertTrue(it.step())
            assertEquals(7L, it.getLong(0))
            assertEquals(3200000L, it.getLong(1))
          }
          writer.usePrepared("SELECT seq FROM sqlite_sequence WHERE name = 'snapshot_table'") {
            assertTrue(it.step())
            assertEquals(99L, it.getLong(0))
          }
        }
      }
    } finally {
      live.close()
      context.deleteDatabase(backupName)
    }
  }

  @Test
  fun detectsPlainSqliteBackupByHeaderWithoutSqliteExtension() = runBlocking {
    val legacyBackup = createLegacyPlainSqliteBackup()
    val restorePlan = planner.withStagedBackup(Uri.fromFile(legacyBackup)) { plan, _ -> plan }

    assertEquals(SnapshotRestorePlan.DatabaseBackup, restorePlan)
  }

  private suspend fun restoreCopy(restorer: SnapshotDatabaseBackupRestorer, source: File): SnapshotDatabaseBackupRestoreResult {
    return planner.withStagedBackup(Uri.fromFile(source)) { _, staged ->
      restorer.restore(staged) { replace -> replace() }
    }
  }

  private fun createLegacyPlainSqliteBackup(): File {
    val legacyBackup = File(context.cacheDir, LEGACY_BACKUP_FILE_NAME)
    SQLiteDatabase.openOrCreateDatabase(legacyBackup, null).use { database ->
      database.execSQL(
        "CREATE TABLE legacy_roombackup (" +
          "id INTEGER NOT NULL PRIMARY KEY, " +
          "value TEXT NOT NULL)"
      )
      database.execSQL(
        "INSERT INTO legacy_roombackup (id, value) VALUES (1, 'restored')"
      )
    }
    return legacyBackup
  }

  private fun cleanTestFiles() {
    stagingDirectory.delete()
    context.deleteDatabase(TEST_DATABASE_NAME)
    File(context.cacheDir, LEGACY_BACKUP_FILE_NAME).delete()
    context.getDatabasePath(TEST_DATABASE_NAME).deleteSidecars()
  }

  private fun File.deleteSidecars() {
    listOf("-wal", "-shm", "-journal")
      .map { suffix -> File("$absolutePath$suffix") }
      .forEach { it.delete() }
  }

  private companion object {
    private const val TEST_DATABASE_NAME = "roombackup_compat_test"
    private const val LEGACY_BACKUP_FILE_NAME = "legacy-roombackup"
  }
}
