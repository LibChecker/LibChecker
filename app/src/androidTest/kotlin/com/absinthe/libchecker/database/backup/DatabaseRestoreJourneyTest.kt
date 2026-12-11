package com.absinthe.libchecker.database.backup

import android.net.Uri
import android.os.Build
import android.os.Process
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.home.ui.MainActivity
import com.absinthe.libchecker.domain.snapshot.backup.usecase.BuildSnapshotRestorePlanUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.RestoreSnapshotDatabaseBackupUseCase
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.koin.core.context.GlobalContext

class DatabaseRestoreJourneyTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val restored = TimeStampItem(20, null, null)

  @Before
  fun requireDisposableEmulator() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("freshEmulatorRestore") == "true")
    check(Build.HARDWARE.startsWith("ranchu") || Build.HARDWARE.startsWith("goldfish"))
  }

  @Test
  fun restoreWithLiveObservers() = runBlocking<Unit> {
    val pid = Process.myPid()
    val database = LCDatabase.getDatabase()
    val live = database.lcDao()
    check(live.getTimeStamps().isEmpty())
    val before = TimeStampItem(10, null, null)
    live.insert(before)
    val selection = GlobalContext.get().get<SnapshotSelection>()
    selection.setCurrentTimestamp(before.timestamp)
    val name = "restore-source"
    val changes = live.observeTimeStamps().produceIn(this)
    try {
      assertEquals(listOf(before), withTimeout(10_000) { changes.receive() })
      val source = LCDatabase.openDatabase(name)
      try {
        source.lcDao().insert(restored)
      } finally {
        source.close()
      }
      val restore = GlobalContext.get().get<RestoreSnapshotDatabaseBackupUseCase>()
      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        scenario.onActivity { check(!it.isFinishing) }
        val planner = GlobalContext.get().get<BuildSnapshotRestorePlanUseCase>()
        val result = planner.withStagedBackup(Uri.fromFile(context.getDatabasePath(name))) { _, staged -> restore(staged) }
        assertTrue(result.message, result.success)
        assertEquals(pid, Process.myPid())
        assertSame(database, LCDatabase.getDatabase())
        assertEquals(listOf(restored), live.getTimeStamps())
        assertEquals(listOf(restored), withTimeout(10_000) { changes.receive() })
        assertEquals(restored.timestamp, selection.getCurrentTimestamp())
        // The source has no app rows. The already running home screen must rebuild them.
        withTimeout(90_000) {
          live.getItemsFlow().first { items -> items.any { it.packageName == context.packageName } }
        }
        scenario.onActivity { check(!it.isFinishing) }
      }
    } finally {
      changes.cancel()
      context.deleteDatabase(name)
    }
  }

  @Test
  fun verifyPersistedDatabase() = runBlocking<Unit> {
    assertEquals(restored.timestamp, GlobalContext.get().get<SnapshotSelection>().getCurrentTimestamp())
    assertEquals(listOf(restored), LCDatabase.getDatabase().lcDao().getTimeStamps())
  }
}
