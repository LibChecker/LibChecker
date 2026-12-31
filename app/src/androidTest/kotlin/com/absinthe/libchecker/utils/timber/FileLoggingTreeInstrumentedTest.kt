package com.absinthe.libchecker.utils.timber

import android.content.Intent
import android.net.Uri
import android.os.StrictMode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.compat.IntentCompat
import com.absinthe.libchecker.domain.settings.repository.SettingsPlatform
import com.absinthe.libchecker.domain.settings.ui.logShareIntent
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import timber.log.Timber

@RunWith(AndroidJUnit4::class)
class FileLoggingTreeInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()

  @get:Rule
  val temporary = TemporaryFolder(instrumentation.targetContext.cacheDir)

  @Test
  @SdkSuppress(minSdkVersion = 28)
  fun stalledWriterKeepsMainThreadDiskFreeAndPreservesUrgentLogs() = runBlocking {
    val scope = CoroutineScope(Dispatchers.IO)
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val violations = mutableListOf<Throwable>()
    val strict = StrictMode.ThreadPolicy.Builder()
      .detectDiskReads()
      .detectDiskWrites()
      .penaltyListener(Runnable::run) { violations.add(it) }
      .build()

    fun onMain(action: () -> Unit) = instrumentation.runOnMainSync {
      val previous = StrictMode.getThreadPolicy()
      try {
        StrictMode.setThreadPolicy(strict)
        action()
      } finally {
        StrictMode.setThreadPolicy(previous)
      }
    }

    try {
      lateinit var tree: FileLoggingTree
      onMain {
        tree = FileLoggingTree(scope) {
          entered.countDown()
          check(release.await(15, TimeUnit.SECONDS))
          temporary.root
        }
        tree.i("first write")
      }
      assertTrue(entered.await(5, TimeUnit.SECONDS))
      onMain {
        repeat(320) { tree.d("low-$it") }
        tree.w("important warning")
        tree.e("important error")
      }
      val ready = async(start = CoroutineStart.UNDISPATCHED) { tree.fileForSharing() }
      assertFalse(ready.isCompleted)
      release.countDown()
      val lines = checkNotNull(ready.await()).readLines()
      instrumentation.waitForIdleSync()
      assertTrue(violations.toString(), violations.isEmpty())
      val low = lines.filter { ": low-" in it }.map { it.substringAfter(": low-").toInt() }
      assertTrue(low.size in 1..254)
      assertEquals(low.indices.toList(), low)
      assertTrue(lines.any { "W/" in it && it.endsWith("important warning") })
      assertTrue(lines.any { "E/" in it && it.endsWith("important error") })
      assertTrue(lines.any { "dropped ${320 - low.size} log entries" in it })
    } finally {
      release.countDown()
      scope.coroutineContext.job.cancelAndJoin()
    }
  }

  @Test
  fun rotationKeepsTwoPreviousLogsAndRecreatesEvictedCurrentFile() = runBlocking {
    val scope = CoroutineScope(Dispatchers.IO)
    try {
      val older = List(4) { index ->
        temporary.newFile("prior-$index.log").apply { check(setLastModified(1_000L * (index + 1))) }
      }
      val other = temporary.newFile("unrelated.txt")
      val tree = FileLoggingTree(scope) { temporary.root }
      assertNull(tree.fileForSharing())
      assertEquals(older.toSet() + other, temporary.root.listFiles()!!.toSet())
      tree.i("before eviction")
      val file = checkNotNull(tree.fileForSharing())
      assertEquals(setOf(file, older[2], older[3], other), temporary.root.listFiles()!!.toSet())
      assertTrue(file.readText().contains("before eviction"))
      assertTrue(file.delete())
      assertNull("Sharing after eviction must not create a blank attachment", tree.fileForSharing())
      assertFalse(file.exists())
      tree.w("after eviction")
      assertEquals(file, tree.fileForSharing())
      assertTrue(file.readText().contains("after eviction"))
      file.writeText("")
      assertNull(tree.fileForSharing())
    } finally {
      scope.coroutineContext.job.cancelAndJoin()
    }
  }

  @Test
  fun unavailableStorageAndStalledWriterNeverReturnAnOldLog() = runBlocking {
    val scope = CoroutineScope(Dispatchers.IO)
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val notADirectory = temporary.newFile("not-a-directory")
    try {
      val tree = FileLoggingTree(scope) {
        entered.countDown()
        check(release.await(15, TimeUnit.SECONDS))
        notADirectory
      }
      tree.e("must not be reported as flushed")
      assertTrue(entered.await(5, TimeUnit.SECONDS))
      // The latch keeps the writer blocked independently of device speed.
      val timeout = withTimeout(8_000) { runCatching { tree.fileForSharing(timeoutMillis = 100) }.exceptionOrNull() }
      assertTrue(timeout is IOException && timeout.message.orEmpty().contains("Timed out"))
      // A second caller is waiting on the same barrier before the failed write finishes.
      val retry = async(start = CoroutineStart.UNDISPATCHED) { runCatching { tree.fileForSharing() }.exceptionOrNull() }
      assertFalse(retry.isCompleted)
      release.countDown()
      val failure = retry.await()
      assertTrue(failure is IOException && !failure.message.orEmpty().contains("Timed out"))
    } finally {
      release.countDown()
      scope.coroutineContext.job.cancelAndJoin()
    }
  }

  @Test
  fun settingsSharesThePlantedTreeAfterFlushingTheLatestMessage() = runBlocking {
    val settings = GlobalContext.get().get<SettingsPlatform>()
    val marker = "share-${Uuid.random()}"
    Timber.w(marker)
    val intent = logShareIntent(checkNotNull(settings.logShareUri().getOrThrow()))
    assertEquals(Intent.ACTION_SEND, intent.action)
    assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    val uri = checkNotNull(IntentCompat.getParcelableExtra<Uri>(intent, Intent.EXTRA_STREAM))
    val stream = checkNotNull(instrumentation.targetContext.contentResolver.openInputStream(uri))
    assertTrue(stream.bufferedReader().useLines { lines -> lines.any { marker in it } })
  }
}
