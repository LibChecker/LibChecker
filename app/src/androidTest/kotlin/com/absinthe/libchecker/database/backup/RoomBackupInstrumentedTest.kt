package com.absinthe.libchecker.database.backup

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import androidx.room3.Room
import androidx.room3.testing.MigrationTestHelper
import androidx.sqlite.driver.AndroidSQLiteDriver
import androidx.sqlite.execSQL
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.data.snapshot.LocalSnapshotDatabaseBackupRestorer
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupRestoreResult
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupRestorer
import com.absinthe.libchecker.domain.snapshot.backup.usecase.BuildSnapshotRestorePlanUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.RestoreSnapshotDatabaseBackupUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.SnapshotRestorePlan
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureBaseline
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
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
    val destination = File.createTempFile("database-export-", ".sqlite3", context.cacheDir)
    try {
      database.lcDao().insert(TimeStampItem(12, null, "exported"))
      destination.writeBytes(ByteArray(2 * 1024 * 1024) { 0x5a })
      val result = withContext(Dispatchers.Main) {
        RoomBackup(context.applicationContext, database, TEST_DATABASE_NAME).backup(Uri.fromFile(destination))
      }
      assertTrue(result.message, result.success)
      assertTrue(context.getDatabasePath(TEST_DATABASE_NAME).readBytes().contentEquals(destination.readBytes()))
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
  fun approvedReplacementStillRequestsRestartWhenItsCallerIsCancelled() = runBlocking {
    val source = File.createTempFile("approved-restore-", ".sqlite3", context.cacheDir)
    val baseline = File(context.cacheDir, "cancelled-restore.baseline")
    val entered = CompletableDeferred<Unit>()
    val release = CompletableDeferred<Unit>()
    val restarted = CompletableDeferred<Boolean>()
    val restorer = object : SnapshotDatabaseBackupRestorer {
      override suspend fun restore(backupFile: File): SnapshotDatabaseBackupRestoreResult {
        entered.complete(Unit)
        release.await()
        return SnapshotDatabaseBackupRestoreResult(false, "replacement failed after close", 14, requiresRestart = true)
      }
    }
    val restore = RestoreSnapshotDatabaseBackupUseCase(
      context.contentResolver,
      restorer,
      SnapshotCaptureBaseline(baseline)
    ) { restarted.complete(it) }
    try {
      val job = launch { restore.restoreStaged(source) }
      withTimeout(5000) { entered.await() }
      job.cancel()
      release.complete(Unit)
      withTimeout(5000) { job.join() }
      assertFalse(withTimeout(5000) { restarted.await() })
      assertFalse(source.exists())
    } finally {
      release.complete(Unit)
      source.delete()
      baseline.delete()
    }
  }

  @Test
  fun failedReplacementKeepsOriginalDatabaseAvailableAfterReopen() = runBlocking {
    val database = LCDatabase.openDatabase(TEST_DATABASE_NAME)
    val original = TimeStampItem(12, null, "original")
    database.lcDao().insert(original)
    val result = RoomBackup(context, database, TEST_DATABASE_NAME)
      .restore(createLegacyPlainSqliteBackup()) { staged, _ ->
        // Simulate losing the staged file between validation and atomic replacement.
        check(staged.delete())
      }
    assertEquals(false, result.success)
    assertEquals(RoomBackupResult.EXIT_CODE_REOPEN_ORIGINAL_DATABASE, result.exitCode)
    val reopened = LCDatabase.openDatabase(TEST_DATABASE_NAME)
    try {
      assertEquals(listOf(original), reopened.lcDao().getTimeStamps())
    } finally {
      reopened.close()
    }
  }

  @Test
  fun rejectsDamagedAndUnrelatedDatabasesThenRestoresAndReopens() = runBlocking {
    val live = LCDatabase.openDatabase(TEST_DATABASE_NAME)
    val sourceName = "roombackup_source_test"
    val incompleteName = "roombackup_incomplete_test"
    val cache = File(context.cacheDir, "restore-test").apply { mkdirs() }
    val baseline = File(context.cacheDir, "restore-test.baseline")
    val damaged = File(context.cacheDir, "damaged.sqlite3")
    val restarts = mutableListOf<Boolean>()
    val restore = RestoreSnapshotDatabaseBackupUseCase(
      context.contentResolver,
      LocalSnapshotDatabaseBackupRestorer(RoomBackup(context, live, TEST_DATABASE_NAME)),
      SnapshotCaptureBaseline(baseline)
    ) { restarts.add(it) }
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
        val result = requireNotNull(restore(Uri.fromFile(file), cache))
        assertFalse("${file.name}: ${result.message}", result.success)
        assertTrue(restarts.isEmpty())
        assertEquals(listOf(original), live.lcDao().getTimeStamps())
        live.lcDao().insert(original)
        assertTrue(cache.listFiles().orEmpty().isEmpty())
      }

      assertRejected(damaged)
      assertRejected(createLegacyPlainSqliteBackup())
      val intact = incomplete.readBytes()
      val schemaChanges = listOf(
        "DROP INDEX index_snapshot_table_timeStamp_packageName",
        "ALTER TABLE snapshot_table ADD COLUMN unexpected TEXT",
        "DROP TABLE snapshot_table"
      )
      for (change in schemaChanges) {
        incomplete.writeBytes(intact)
        SQLiteDatabase.openOrCreateDatabase(incomplete, null).use { it.execSQL(change) }
        assertRejected(incomplete)
      }

      val result = requireNotNull(restore(Uri.fromFile(valid), cache))
      assertTrue(result.message, result.success)
      assertEquals(listOf(true), restarts)
      assertTrue(originalBackup.contentEquals(valid.readBytes()))
      assertTrue(cache.listFiles().orEmpty().isEmpty())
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
      cache.delete()
    }
  }

  @Test
  fun stagedRestoreUsesInspectedBytesEvenWhenSourceChanges() = runBlocking {
    val source = File.createTempFile("external-", ".lcss", context.cacheDir)
    val original = "SQLite format 3\u0000original"
    try {
      source.writeText(original)
      val planner = BuildSnapshotRestorePlanUseCase(context.contentResolver)
      val staged = planner.withStagedBackup(Uri.fromFile(source), context.cacheDir) { plan, file ->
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
  fun restoreUsesDocumentPathInsteadOfQueryOrFragment() = runBlocking {
    val plan = BuildSnapshotRestorePlanUseCase(context.contentResolver)
    val database = Uri.parse("content://missing.provider/backup.SQLITE3?download=1#copy")
    val archive = Uri.parse("content://missing.provider/backup.lcss?name=other.sqlite3")

    assertTrue(plan.shouldRestoreFromLaunchUri(database))
    assertEquals(SnapshotRestorePlan.DatabaseBackup, plan(database))
    assertEquals(SnapshotRestorePlan.ArchiveBackup, plan(archive))
  }

  @Test
  fun restoresPlainSqliteBackupCreatedByLegacyRoomBackup() = runBlocking {
    val legacyBackup = createLegacyPlainSqliteBackup()
    // Restore closes the supplied database; never close the application's shared instance.
    val database = Room.databaseBuilder(context, LCDatabase::class.java, TEST_DATABASE_NAME).build()
    val restoreResult = RoomBackup(context, database, TEST_DATABASE_NAME).restore(legacyBackup)

    assertTrue(restoreResult.message, restoreResult.success)
    assertEquals(RoomBackupResult.EXIT_CODE_SUCCESS, restoreResult.exitCode)
    assertRestoredDatabaseContent()
  }

  @Test
  fun detectsPlainSqliteBackupByHeaderWithoutSqliteExtension() = runBlocking {
    val legacyBackup = createLegacyPlainSqliteBackup()
    val restorePlan = BuildSnapshotRestorePlanUseCase(context.contentResolver)(Uri.fromFile(legacyBackup))

    assertEquals(SnapshotRestorePlan.DatabaseBackup, restorePlan)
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

  private fun assertRestoredDatabaseContent() {
    val restoredDatabase = context.getDatabasePath(TEST_DATABASE_NAME)
    assertTrue(restoredDatabase.exists())

    SQLiteDatabase.openDatabase(
      restoredDatabase.absolutePath,
      null,
      SQLiteDatabase.OPEN_READONLY
    ).use { database ->
      database.rawQuery(
        "SELECT value FROM legacy_roombackup WHERE id = 1",
        emptyArray()
      ).use { cursor ->
        assertTrue(cursor.moveToFirst())
        assertEquals("restored", cursor.getString(0))
      }
    }
  }

  private fun cleanTestFiles() {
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
