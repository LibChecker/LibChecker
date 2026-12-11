package com.absinthe.libchecker.domain.app.list.export

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExportDocumentTest {
  @get:Rule val files = TemporaryFolder()

  @Test
  fun cancellationAtCommitBoundaryLeavesDestinationUntouched() = runBlocking {
    val staged = CompletableDeferred<Unit>()
    var opened = false
    val job = launch {
      writeStagedDocument(
        cacheDirectory = { files.root },
        open = {
          opened = true
          ByteArrayOutputStream()
        },
        beforeCommit = {
          staged.complete(Unit)
          awaitCancellation()
        }
      ) { it.write(42) }
    }
    withTimeout(10000) { staged.await() }
    job.cancelAndJoin()
    assertTrue(!opened)
    assertTrue(files.root.listFiles()!!.isEmpty())
  }

  @Test
  fun cancellationDuringSuccessfulCloseKeepsCommittedDocument() = runBlocking {
    val closing = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    var committed = false
    val stream = object : ByteArrayOutputStream() {
      override fun close() {
        closing.complete(Unit)
        check(release.await(10, TimeUnit.SECONDS))
      }
    }
    val job = launch {
      committed = writeStagedDocument({ files.root }, { stream }) {
        it.write(42)
        true
      }
    }
    withTimeout(10000) { closing.await() }
    job.cancel()
    release.countDown()
    job.join()
    assertTrue(committed)
    assertEquals(42, stream.toByteArray().single().toInt())
    assertTrue(files.root.listFiles()!!.isEmpty())
  }

  @Test
  fun closesProviderExactlyOnceAfterFinishingArchive() = runBlocking {
    var closes = 0
    val stream = object : ByteArrayOutputStream() {
      override fun close() {
        closes++
      }
    }
    writeStagedDocument({ files.root }, { stream }) {
      LcAppsArchiveWriter(it).use { archive -> archive.writeReports {} }
      assertEquals(0, stream.size())
    }
    assertTrue(stream.size() > 0)
    assertEquals(1, closes)
  }

  @Test
  fun closeFailureSurfacesAndRemovesOnlyPrivateCopy() = runBlocking {
    val stream = object : ByteArrayOutputStream() {
      override fun close() = throw IOException("close")
    }
    val thrown = runCatching { writeStagedDocument({ files.root }, { stream }) { it.write(1) } }.exceptionOrNull()
    assertTrue(thrown is IOException)
    assertEquals("close", thrown?.message)
    assertTrue(files.root.listFiles()!!.isEmpty())
  }

  @Test
  fun cancellationWhileStagingPreservesExistingDestination() = runBlocking {
    val destination = files.newFile().apply { writeText("original") }
    val started = CompletableDeferred<Unit>()
    val job = launch {
      writeStagedDocument<Unit>({ files.root }, { destination.outputStream() }) {
        it.write(1)
        started.complete(Unit)
        awaitCancellation()
      }
    }
    withTimeout(10000) { started.await() }
    job.cancelAndJoin()
    assertEquals("original", destination.readText())
    assertEquals(listOf(destination), files.root.listFiles()!!.toList())
  }

  @Test
  fun providerWriteFailureIsReportedAndPrivateCopyIsRemoved() = runBlocking {
    val destination = object : ByteArrayOutputStream() {
      override fun write(bytes: ByteArray, offset: Int, length: Int) = throw IOException("write")
    }
    val failure = runCatching {
      writeStagedDocument({ files.root }, { destination }) { it.write(42) }
    }.exceptionOrNull()
    assertTrue(failure is IOException)
    assertEquals("write", failure?.message)
    assertTrue(files.root.listFiles()!!.isEmpty())
  }

  @Test
  fun failedOpenPreservesExistingDestination() = runBlocking {
    val destination = files.newFile().apply { writeText("original") }
    val failure = runCatching {
      writeStagedDocument({ files.root }, { throw IOException("open") }) { it.write(1) }
    }.exceptionOrNull()
    assertTrue(failure is IOException)
    assertEquals("original", destination.readText())
    assertEquals(listOf(destination), files.root.listFiles()!!.toList())
  }
}
