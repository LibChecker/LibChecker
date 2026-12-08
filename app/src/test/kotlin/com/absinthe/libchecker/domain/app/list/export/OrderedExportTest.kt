package com.absinthe.libchecker.domain.app.list.export

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class OrderedExportTest {
  @Test
  fun slowFirstResultBoundsWorkAndPreservesOrder() = runBlocking {
    val secondReady = CompletableDeferred<Unit>()
    val started = mutableListOf<Int>()
    val written = mutableListOf<Int>()
    withTimeout(5000) {
      LcAppsExporter.processInOrder(listOf(1, 2, 3, 4), 2, { _, value ->
        started.add(value)
        if (value == 1) secondReady.await()
        if (value == 2) secondReady.complete(Unit)
        value
      }) { value ->
        if (written.isEmpty()) assertEquals(setOf(1, 2), started.toSet())
        written.add(value)
      }
    }
    assertEquals(listOf(1, 2, 3, 4), written)
  }

  @Test
  fun writerFailureCancelsPendingWork() = runBlocking {
    val started = CompletableDeferred<Unit>()
    val stopped = CompletableDeferred<Unit>()
    val failure = runCatching {
      withTimeout(5000) {
        LcAppsExporter.processInOrder(listOf(1, 2), 2, { _, value ->
          if (value == 1) {
            started.await()
          } else {
            try {
              started.complete(Unit)
              kotlinx.coroutines.awaitCancellation()
            } finally {
              stopped.complete(Unit)
            }
          }
        }) {
          error("write failed")
        }
      }
    }.exceptionOrNull()
    assertEquals("write failed", failure?.message)
    org.junit.Assert.assertTrue(stopped.isCompleted)
  }
}
