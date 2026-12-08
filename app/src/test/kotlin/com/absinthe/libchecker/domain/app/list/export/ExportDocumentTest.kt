package com.absinthe.libchecker.domain.app.list.export

import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportDocumentTest {
  @Test
  fun cancellationDuringSuccessfulCloseKeepsCommittedDocument() = runBlocking {
    val closing = CompletableDeferred<Unit>()
    val release = java.util.concurrent.CountDownLatch(1)
    var committed = false
    var deleted = false
    val stream = object : ByteArrayOutputStream() {
      override fun close() {
        closing.complete(Unit)
        check(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
      }
    }
    val job = launch {
      committed = writeCreatedDocument({ stream }, {
        deleted = true
        true
      }) { true }
    }
    closing.await()
    job.cancel()
    release.countDown()
    job.join()
    assertTrue(committed)
    assertEquals(false, deleted)
  }

  @Test
  fun closesProviderExactlyOnceAfterFinishingArchive() = runBlocking {
    var closes = 0
    val stream = object : ByteArrayOutputStream() {
      override fun close() {
        closes++
      }
    }
    writeCreatedDocument({ stream }, { error("Committed document deleted") }) {
      LcAppsArchiveWriter(it).use { archive -> archive.writeReports {} }
      assertEquals(0, closes)
    }
    assertEquals(1, closes)
  }

  @Test
  fun closeFailureIsPrimaryEvenWhenCleanupFails() = runBlocking {
    val failure = IOException("close")
    val stream = object : ByteArrayOutputStream() {
      override fun close() = throw failure
    }
    val thrown = runCatching { writeCreatedDocument({ stream }, { false }) { Unit } }.exceptionOrNull()
    assertTrue(thrown is IOException)
    assertEquals("close", thrown?.message)
    assertTrue(requireNotNull(thrown).suppressed.single() is ResidualDocument)
  }

  @Test
  fun cancellationClosesBeforeDeleting() = runBlocking {
    val started = CompletableDeferred<Unit>()
    val events = mutableListOf<String>()
    val stream = object : ByteArrayOutputStream() {
      override fun close() {
        events.add("close")
      }
    }
    val job = launch {
      writeCreatedDocument<Unit>({ stream }, { events.add("delete") }) {
        started.complete(Unit)
        awaitCancellation()
      }
    }
    started.await()
    job.cancelAndJoin()
    assertEquals(listOf("close", "delete"), events)
  }

  @Test
  fun failedOpenCleansTheNewDocument() = runBlocking {
    var deleted = false
    val failure = runCatching {
      writeCreatedDocument({ throw IOException("open") }, {
        deleted = true
        true
      }) { Unit }
    }.exceptionOrNull()
    assertTrue(failure is IOException)
    assertTrue(deleted)
  }
}
