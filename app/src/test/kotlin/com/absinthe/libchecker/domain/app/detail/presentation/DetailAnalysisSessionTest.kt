package com.absinthe.libchecker.domain.app.detail.presentation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailAnalysisSessionTest {
  @Test
  fun replacingAnArchiveKeepsItsPackageModeIsolatedFromThePreview() = runBlocking {
    val archive = DetailAnalysisSession(this, 1, DetailAnalysisTarget.Archive("file"), "bundle.apks")
    val preview = DetailAnalysisSession(this, 2, DetailAnalysisTarget.Preview("url"))
    try {
      archive.refreshRequired = true
      archive.close()
      assertTrue(archive.packageState.isApk)
      assertEquals("bundle.apks", archive.packageState.archiveDisplayName)
      assertTrue(preview.packageState.isApkPreview)
      assertFalse(preview.packageState.isApk)
      assertFalse(preview.refreshRequired)
      assertFalse(preview.packageState.hasPackageInfo())
    } finally {
      archive.close()
      preview.close()
    }
  }

  @Test
  fun externalReaderCannotPublishAfterItsTargetCloses() = runBlocking {
    val session = DetailAnalysisSession(this, 1, DetailAnalysisTarget.Installed("same"))
    val entered = CompletableDeferred<Unit>()
    val finish = CompletableDeferred<Unit>()
    val result = async {
      runCatching {
        session.read {
          entered.complete(Unit)
          finish.await()
          "obsolete"
        }
      }
    }
    entered.await()
    session.close()
    finish.complete(Unit)
    assertTrue(result.await().exceptionOrNull() is CancellationException)
    assertTrue(runCatching { session.read { "obsolete" } }.exceptionOrNull() is CancellationException)
  }

  @Test
  fun replacementCanFinishWhileCancelledReaderStillOwnsItsInput() = runBlocking {
    val target = DetailAnalysisTarget.Installed("same")
    val old = DetailAnalysisSession(this, 1, target)
    val entered = CompletableDeferred<Unit>()
    val finish = CompletableDeferred<Unit>()
    var releases = 0
    old.releaseWhenFinished { releases++ }
    val reader = old.scope.launch {
      withContext(NonCancellable) {
        entered.complete(Unit)
        finish.await()
      }
    }
    val replacement = DetailAnalysisSession(this, 2, target)
    try {
      entered.await()
      old.close()
      old.close()
      assertTrue(reader.isCancelled)
      assertFalse(reader.isCompleted)
      val published = mutableListOf<Long>()
      old.scope.launch { published.add(old.id) }.join()
      replacement.scope.launch { published.add(replacement.id) }.join()
      assertEquals(listOf(2L), published)
      assertEquals(0, releases)
    } finally {
      finish.complete(Unit)
      old.close()
      replacement.close()
    }
    reader.join()
    assertEquals(1, releases)
  }
}
