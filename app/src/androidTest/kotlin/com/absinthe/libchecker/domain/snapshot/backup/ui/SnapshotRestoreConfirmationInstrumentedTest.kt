package com.absinthe.libchecker.domain.snapshot.backup.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Button
import androidx.core.content.FileProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.platform.view.inspector.WindowInspectorCompat
import com.absinthe.libchecker.R
import com.absinthe.libchecker.awaitActivity
import com.absinthe.libchecker.domain.home.ui.MainActivity
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotRestoreConfirmationInstrumentedTest {
  @Test
  fun externalDatabaseRequiresConfirmationAfterRecreation() {
    checkConfirmation("SQLite format 3\u0000", R.string.album_replace_database)
  }

  @Test
  fun externalArchiveRequiresConfirmationAfterRecreation() {
    checkConfirmation("archive", R.string.album_merge_archive)
  }

  @Test
  fun externalViewOnlyMatchesBackupFilePaths() {
    for (path in listOf(
      "content://provider/LibChecker-Snapshot-Backups.lcss",
      "content://provider/LibChecker-Snapshot-Backups.sqlite3",
      "content://provider/LibChecker-Snapshot-Backups.lcss.gz",
      "content://provider/LibChecker-Snapshot-Backups.sqlite3.gz"
    )) {
      assertTrue("$path was not matched", matchesExternalView(path))
    }
    for (path in listOf(
      "content://provider/photo.jpg",
      "content://provider/notes.txt",
      "content://provider/archive.zip",
      "content://provider/LibChecker-Snapshot-Backups.lcss.bak"
    )) {
      assertFalse("$path was matched", matchesExternalView(path))
    }
  }

  private fun matchesExternalView(path: String): Boolean {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val intent = Intent(Intent.ACTION_VIEW).setData(Uri.parse(path))
    return context.packageManager
      .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
      .any { it.activityInfo.name == MainActivity::class.java.name }
  }

  private fun checkConfirmation(content: String, action: Int) {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val file = File.createTempFile("confirmation", ".lcss", context.cacheDir)
    try {
      file.writeText(content)
      val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
      val intent = Intent(context, MainActivity::class.java)
        .setAction(Intent.ACTION_VIEW)
        .setData(uri)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
      ActivityScenario.launch<MainActivity>(intent).use { scenario ->
        val first = awaitConfirmation(scenario, action)
        scenario.recreate()
        scenario.awaitActivity("Original confirmation still attached") { !first.isAttachedToWindow }
        val replacement = awaitConfirmation(scenario, action)
        scenario.onActivity { assertTrue(replacement.performClick()) }
        scenario.awaitActivity("Confirmation not dismissed after cancellation") { !replacement.isAttachedToWindow }
      }
    } finally {
      file.delete()
    }
  }

  private fun awaitConfirmation(scenario: ActivityScenario<MainActivity>, action: Int): Button {
    lateinit var cancel: Button
    scenario.awaitActivity("Missing restore confirmation for resource $action", 15_000) { activity ->
      val window = WindowInspectorCompat.getGlobalWindowViews().firstOrNull {
        it.isShown && it.findViewById<Button>(android.R.id.button1)?.text == activity.getString(action)
      } ?: return@awaitActivity false
      cancel = window.findViewById(android.R.id.button2)
      cancel.isAttachedToWindow && cancel.isShown && cancel.isEnabled && cancel.isLaidOut
    }
    return cancel
  }
}
