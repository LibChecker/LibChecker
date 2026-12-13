package com.absinthe.libchecker.domain.snapshot.backup.ui

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Button
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.view.descendants
import androidx.lifecycle.Lifecycle
import androidx.room3.useReaderConnection
import androidx.room3.withReadTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.platform.view.inspector.WindowInspectorCompat
import com.absinthe.libchecker.R
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.home.ui.MainActivity
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.backup.model.SnapshotBackupTarget
import com.absinthe.libchecker.domain.snapshot.backup.presentation.SnapshotBackupViewModel
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupExportResult
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseBackupExporter
import com.absinthe.libchecker.domain.snapshot.backup.repository.SnapshotDatabaseFileRepository
import com.absinthe.libchecker.domain.snapshot.backup.usecase.CreateSnapshotDatabaseBackupUseCase
import com.absinthe.libchecker.domain.snapshot.backup.usecase.GetSnapshotBackupTargetUseCase
import com.absinthe.libchecker.ui.preference.view.PreferenceItemView
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.androidx.viewmodel.ext.android.getViewModel
import org.koin.core.context.GlobalContext
import org.koin.core.context.loadKoinModules
import org.koin.dsl.module

class SnapshotBackupLifecycleInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()

  @Test
  fun backupSizeComesFromTheLiveApplicationDatabase() = runBlocking {
    val koin = GlobalContext.get()
    val db = koin.get<LCDatabase>()
    val sizes = koin.get<SnapshotDatabaseFileRepository>()
    db.withReadTransaction {
      val expected = db.useReaderConnection { connection ->
        suspend fun read(sql: String) = connection.usePrepared(sql) {
          check(it.step())
          it.getLong(0)
        }
        read("PRAGMA main.page_count") * read("PRAGMA main.page_size")
      }
      val actual = sizes.getDatabaseSizeBytes()
      instrumentation.sendStatus(0, android.os.Bundle().apply { putString("stream", "Backup bytes: application=$expected selected=$actual\n") })
      assertTrue(expected > 0L)
      assertEquals(expected, actual)
    }
  }

  @Test
  fun queuedRestoreKeepsUnconsumedCompletionUntilThePageResumes() {
    val context = instrumentation.targetContext
    val first = File.createTempFile("queued-first-", ".lcss", context.cacheDir)
    val second = File.createTempFile("queued-second-", ".lcss", context.cacheDir)
    try {
      first.writeText("archive")
      second.writeText("archive")
      val firstUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", first)
      val secondUri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", second)
      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        lateinit var model: SnapshotBackupViewModel
        scenario.onActivity { activity ->
          val fragment = SnapshotBackupBottomSheetDialogFragment.newInstance(firstUri)
          fragment.showNow(activity.supportFragmentManager, TAG)
          model = fragment.getViewModel()
        }
        val confirmation = runBlocking {
          withTimeout(10_000) { model.uiState.first { it.confirmation != null }.confirmation!! }
        }
        scenario.moveToState(Lifecycle.State.CREATED)
        confirmation.respond(false)
        val completed = runBlocking {
          withTimeout(10_000) { model.uiState.first { it.restore is SnapshotBackupViewModel.RestoreState.Completed }.restore }
        }
        scenario.onActivity { activity ->
          (activity.supportFragmentManager.findFragmentByTag(TAG) as SnapshotBackupBottomSheetDialogFragment)
            .restoreFromLaunchUri(secondUri)
          assertSame("Queued requests must not discard a completion before it releases the active URI", completed, model.uiState.value.restore)
        }
        scenario.moveToState(Lifecycle.State.RESUMED)
        val next = runBlocking {
          withTimeout(10_000) {
            model.uiState.first {
              it.restore == SnapshotBackupViewModel.RestoreState.Running(secondUri) && it.confirmation != null
            }
          }
        }
        next.confirmation!!.respond(false)
      }
    } finally {
      first.delete()
      second.delete()
    }
  }

  @Test
  fun databaseExportSurvivesRecreationAndPublishesWhileStopped() {
    val release = CompletableDeferred<Unit>()
    val started = CompletableDeferred<Unit>()
    val calls = AtomicInteger()
    val destination = Uri.parse("content://test/backup.sqlite3")
    val exporter = object : SnapshotDatabaseBackupExporter {
      override suspend fun export(destination: Uri): SnapshotDatabaseBackupExportResult {
        calls.incrementAndGet()
        started.complete(Unit)
        release.await()
        return SnapshotDatabaseBackupExportResult(true, "success", 0)
      }
    }
    withExporter(exporter) {
      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        lateinit var original: SnapshotBackupViewModel
        scenario.onActivity { activity ->
          val fragment = SnapshotBackupBottomSheetDialogFragment.newInstance()
          fragment.showNow(activity.supportFragmentManager, TAG)
          original = fragment.getViewModel()
          original.createDatabaseBackup(destination)
        }
        runBlocking { withTimeout(10_000) { started.await() } }
        scenario.recreate()
        scenario.onActivity { activity ->
          assertSame(original, activity.backupModel())
          assertEquals(SnapshotBackupViewModel.BackupState.Running, original.uiState.value.backup)
        }
        scenario.moveToState(Lifecycle.State.CREATED)
        release.complete(Unit)
        runBlocking {
          withTimeout(10_000) {
            original.uiState.first { it.backup is SnapshotBackupViewModel.BackupState.Completed }
          }
        }
        scenario.moveToState(Lifecycle.State.RESUMED)
        scenario.awaitResultDialog()
        scenario.onActivity {
          assertEquals(SnapshotBackupViewModel.BackupState.Idle, original.uiState.value.backup)
          resultWindow()?.findViewById<Button>(android.R.id.button1)?.performClick()
        }
        scenario.recreate()
        scenario.onActivity { activity ->
          assertSame(original, activity.backupModel())
          assertFalse("Consumed completion was replayed", resultWindow() != null)
        }
        assertEquals(1, calls.get())
      }
    }
  }

  @Test
  fun cancelledDatabasePickerDoesNotStartAnExportOrShowLoading() {
    val calls = AtomicInteger()
    val pickerIntents = LinkedBlockingQueue<Intent>()
    val monitor = object : Instrumentation.ActivityMonitor() {
      override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
        if (intent.action != Intent.ACTION_CREATE_DOCUMENT) return null
        pickerIntents.add(intent)
        return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
      }
    }
    val exporter = object : SnapshotDatabaseBackupExporter {
      override suspend fun export(destination: Uri): SnapshotDatabaseBackupExportResult {
        calls.incrementAndGet()
        error("Cancelled picker must not export")
      }
    }
    instrumentation.addMonitor(monitor)
    try {
      withExporter(exporter) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
          scenario.onActivity { activity ->
            val fragment = SnapshotBackupBottomSheetDialogFragment.newInstance()
            fragment.showNow(activity.supportFragmentManager, TAG)
            val action = (fragment.requireView() as ViewGroup).descendants
              .filterIsInstance<PreferenceItemView>()
              .single { it.findViewById<TextView>(android.R.id.title).text == activity.getString(R.string.album_backup_summary) }
            assertTrue(action.performClick())
          }
          scenario.chooseBackup(android.R.id.button1, pickerIntents)
          val intent = requireNotNull(pickerIntents.poll(10, TimeUnit.SECONDS))
          assertEquals("application/vnd.sqlite3", intent.type)
          assertTrue(intent.getStringExtra(Intent.EXTRA_TITLE).orEmpty().endsWith(".sqlite3"))
          instrumentation.waitForIdleSync()
          scenario.recreate()
          scenario.onActivity { activity ->
            val state = activity.backupModel().uiState.value
            assertEquals(SnapshotBackupViewModel.BackupState.Idle, state.backup)
            assertFalse(state.loading)
          }
          assertEquals(0, calls.get())
        }
      }
    } finally {
      instrumentation.removeMonitor(monitor)
    }
  }

  @Test
  fun recreatedScopeOpensSnapshotsOnlyOnceAndCancelledPickerResumesRestore() {
    verifyCancelledBackupWithQueuedRestore(android.R.id.button3)
  }

  @Test
  fun cancellingRecreatedScopeResumesRestoreWithoutOpeningAPicker() {
    verifyCancelledBackupWithQueuedRestore(android.R.id.button2)
  }

  private fun verifyCancelledBackupWithQueuedRestore(button: Int) {
    val context = instrumentation.targetContext
    val archive = File.createTempFile("pending-", ".lcss", context.cacheDir)
    val pickerIntents = LinkedBlockingQueue<Intent>()
    val monitor = object : Instrumentation.ActivityMonitor() {
      override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
        if (intent.action != Intent.ACTION_CREATE_DOCUMENT) return null
        pickerIntents.add(intent)
        return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
      }
    }
    val calls = AtomicInteger()
    val exporter = object : SnapshotDatabaseBackupExporter {
      override suspend fun export(destination: Uri): SnapshotDatabaseBackupExportResult {
        calls.incrementAndGet()
        error("No database export was requested")
      }
    }
    instrumentation.addMonitor(monitor)
    try {
      archive.writeText("archive")
      val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", archive)
      withExporter(exporter) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
          lateinit var model: SnapshotBackupViewModel
          scenario.onActivity { activity ->
            val fragment = SnapshotBackupBottomSheetDialogFragment.newInstance()
            fragment.showNow(activity.supportFragmentManager, TAG)
            model = fragment.getViewModel()
            val action = (fragment.requireView() as ViewGroup).descendants.filterIsInstance<PreferenceItemView>()
              .single { it.findViewById<TextView>(android.R.id.title).text == activity.getString(R.string.album_backup_summary) }
            repeat(2) { assertTrue(action.performClick()) }
            fragment.restoreFromLaunchUri(uri)
          }
          runBlocking {
            withTimeout(10_000) { model.uiState.first { it.backup == SnapshotBackupViewModel.BackupState.Choosing } }
          }
          scenario.recreate()
          scenario.onActivity { activity ->
            assertSame(model, activity.backupModel())
            assertEquals(SnapshotBackupViewModel.RestoreState.Idle, model.uiState.value.restore)
            assertFalse(model.uiState.value.loading)
          }
          scenario.chooseBackup(button, pickerIntents)
          if (button == android.R.id.button3) {
            val intent = requireNotNull(pickerIntents.poll(10, TimeUnit.SECONDS))
            assertEquals("*/*", intent.type)
            assertTrue(intent.getStringExtra(Intent.EXTRA_TITLE).orEmpty().endsWith(".lcss"))
          }
          val ready = runBlocking {
            withTimeout(10_000) { model.uiState.first { it.confirmation != null } }
          }
          assertEquals(SnapshotBackupViewModel.BackupState.Idle, ready.backup)
          assertEquals(SnapshotBackupViewModel.RestoreState.Running(uri), ready.restore)
          ready.confirmation!!.respond(false)
          runBlocking { withTimeout(10_000) { model.uiState.first { it.idle } } }
          scenario.recreate()
          scenario.onActivity { assertTrue(it.backupModel().uiState.value.idle) }
          assertTrue("Unexpected additional document picker", pickerIntents.isEmpty())
          assertEquals(0, calls.get())
        }
      }
    } finally {
      instrumentation.removeMonitor(monitor)
      archive.delete()
    }
  }

  @Test
  fun pendingSystemPickerCanBeCancelledAfterCallerRecreation() {
    val calls = AtomicInteger()
    val pickerStarted = LinkedBlockingQueue<Intent>()
    val monitor = object : Instrumentation.ActivityMonitor() {
      override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
        if (intent.action == Intent.ACTION_CREATE_DOCUMENT) pickerStarted.add(intent)
        return null // Exercise the system picker and the Fragment's real result registration.
      }
    }
    val exporter = object : SnapshotDatabaseBackupExporter {
      override suspend fun export(destination: Uri): SnapshotDatabaseBackupExportResult {
        calls.incrementAndGet()
        error("Cancelled picker must not export")
      }
    }
    instrumentation.addMonitor(monitor)
    try {
      withExporter(exporter) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
          lateinit var model: SnapshotBackupViewModel
          var originalActivity = 0
          scenario.onActivity { activity ->
            originalActivity = System.identityHashCode(activity)
            val fragment = SnapshotBackupBottomSheetDialogFragment.newInstance()
            fragment.showNow(activity.supportFragmentManager, TAG)
            model = fragment.getViewModel()
            val action = (fragment.requireView() as ViewGroup).descendants
              .filterIsInstance<PreferenceItemView>()
              .single { it.findViewById<TextView>(android.R.id.title).text == activity.getString(R.string.album_backup_summary) }
            assertTrue(action.performClick())
          }
          // The first DocumentsUI event can come from its starting window.
          val automation = instrumentation.uiAutomation
          @Suppress("DEPRECATION")
          automation.executeAndWaitForEvent(
            { scenario.chooseBackup(android.R.id.button1, pickerStarted) },
            { event ->
              event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
                event.packageName?.toString()?.endsWith("documentsui") == true
            },
            20_000
          ).recycle()
          val intent = checkNotNull(pickerStarted.poll(10, TimeUnit.SECONDS))
          val title = checkNotNull(intent.getStringExtra(Intent.EXTRA_TITLE))

          // Request recreation while the result is outstanding, without bringing the caller forward.
          scenario.onActivity { it.recreate() }
          instrumentation.waitForIdleSync()
          automation.awaitBackupPicker(title)
          assertEquals(SnapshotBackupViewModel.BackupState.Picking, model.uiState.value.backup)
          assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))

          // Let the real cancellation resume the caller instead of forcing it to the foreground.
          awaitPickerState("Backup cancellation did not resume the caller") {
            scenario.state == Lifecycle.State.RESUMED && model.uiState.value.backup == SnapshotBackupViewModel.BackupState.Idle
          }
          scenario.onActivity { activity ->
            assertTrue(originalActivity != System.identityHashCode(activity))
            assertSame(model, activity.backupModel())
            assertEquals(SnapshotBackupViewModel.BackupState.Idle, model.uiState.value.backup)
            assertFalse(model.uiState.value.loading)
          }
          assertTrue("Recreation launched another picker", pickerStarted.isEmpty())
          assertEquals(0, calls.get())
        }
      }
    } finally {
      instrumentation.removeMonitor(monitor)
    }
  }

  private fun UiAutomation.awaitBackupPicker(title: String) {
    val info = serviceInfo
    val originalFlags = info.flags
    try {
      info.flags = originalFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
      serviceInfo = info
      // Match the requested file, not the splash screen or a localized button label.
      val name = title.substringBeforeLast('.')
      awaitPickerState("DocumentsUI did not focus the backup file picker") {
        hasFocusedBackupPicker(name)
      }
    } finally {
      info.flags = originalFlags
      serviceInfo = info
    }
  }

  @Suppress("DEPRECATION")
  private fun UiAutomation.hasFocusedBackupPicker(name: String): Boolean {
    val candidates = windows
    val root = try {
      candidates.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }?.root
    } finally {
      candidates.forEach { it.recycle() }
    } ?: return false
    val matches = try {
      if (root.packageName?.toString()?.endsWith("documentsui") != true) return false
      root.findAccessibilityNodeInfosByText(name)
    } finally {
      root.recycle()
    }
    return try {
      matches.any { it.isVisibleToUser && it.isEnabled && it.isEditable }
    } finally {
      matches.forEach { it.recycle() }
    }
  }

  private fun awaitPickerState(message: String, ready: () -> Boolean) {
    val deadline = SystemClock.elapsedRealtime() + 20_000
    while (!ready()) {
      check(SystemClock.elapsedRealtime() < deadline) { message }
      SystemClock.sleep(50)
    }
  }

  @Test
  fun backupUsesStrictSizeBoundaryOnlyWhenHistoryExists() = runBlocking {
    var present = false
    val snapshots = object : SnapshotRepository by GlobalContext.get().get<SnapshotRepository>() {
      override suspend fun getTimeStamps(): List<TimeStampItem> = error("Should not load timestamps")
      override suspend fun timestampCount() = if (present) 1 else 0
    }
    var size = 100L * 1024 * 1024
    val target = GetSnapshotBackupTargetUseCase(
      object : SnapshotDatabaseFileRepository {
        override suspend fun getDatabaseSizeBytes(): Long {
          assertTrue(present)
          if (size < 0) throw java.io.IOException("unavailable")
          return size
        }
      },
      snapshots
    )
    assertEquals(SnapshotBackupTarget.Empty, target())
    present = true
    assertTrue(target() is SnapshotBackupTarget.Archive)
    size += 4096
    assertEquals(SnapshotBackupTarget.Database, target())
    size = -1
    assertTrue(target() is SnapshotBackupTarget.Archive)
  }

  private fun ActivityScenario<MainActivity>.chooseBackup(button: Int, intents: LinkedBlockingQueue<Intent>) {
    val deadline = SystemClock.elapsedRealtime() + 10_000
    while (SystemClock.elapsedRealtime() < deadline) {
      var chosen = false
      onActivity {
        assertTrue("Database picker opened without a scope choice", intents.isEmpty())
        val root = WindowInspectorCompat.getGlobalWindowViews().firstOrNull { view ->
          val message = view.findViewById<TextView>(android.R.id.message)?.text ?: ""
          view.isShown && ".sqlite3" in message && ".lcss" in message
        }
        if (root != null) chosen = root.findViewById<Button>(button).performClick()
      }
      if (chosen) return
      SystemClock.sleep(30)
    }
    error("No backup scope prompt")
  }

  private fun withExporter(exporter: SnapshotDatabaseBackupExporter, block: () -> Unit) {
    val koin = GlobalContext.get()
    val originalExport = koin.get<CreateSnapshotDatabaseBackupUseCase>()
    val originalTarget = koin.get<GetSnapshotBackupTargetUseCase>()
    val snapshots = object : SnapshotRepository by koin.get<SnapshotRepository>() {
      override suspend fun timestampCount() = 1
    }
    val largeDatabase = object : SnapshotDatabaseFileRepository {
      override suspend fun getDatabaseSizeBytes() = 101L * 1024 * 1024
    }
    loadKoinModules(
      module {
        factory { CreateSnapshotDatabaseBackupUseCase(exporter) }
        factory { GetSnapshotBackupTargetUseCase(largeDatabase, snapshots) }
      }
    )
    try {
      block()
    } finally {
      loadKoinModules(
        module {
          factory { originalExport }
          factory { originalTarget }
        }
      )
    }
  }

  private fun MainActivity.backupModel(): SnapshotBackupViewModel {
    return (supportFragmentManager.findFragmentByTag(TAG) as SnapshotBackupBottomSheetDialogFragment).getViewModel()
  }

  private fun resultWindow() = WindowInspectorCompat.getGlobalWindowViews().firstOrNull { root ->
    root.isShown && root.findViewById<TextView>(android.R.id.message)?.text ==
      instrumentation.targetContext.getString(R.string.album_backup_database_detail)
  }

  private fun ActivityScenario<MainActivity>.awaitResultDialog() {
    val deadline = SystemClock.elapsedRealtime() + 10_000
    while (SystemClock.elapsedRealtime() < deadline) {
      var shown = false
      onActivity { shown = resultWindow() != null }
      if (shown) return
      SystemClock.sleep(50)
    }
    error("Backup completion was not displayed after recreation")
  }

  private companion object {
    const val TAG = "backupLifecycleTest"
  }
}
