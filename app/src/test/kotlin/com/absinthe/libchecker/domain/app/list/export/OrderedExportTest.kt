package com.absinthe.libchecker.domain.app.list.export

import com.absinthe.libchecker.utils.processInOrder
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
      processInOrder(listOf(1, 2, 3, 4), 2, { _, value ->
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
  fun slowConsumerBoundsSubmittedWorkEvenForLargeInputs() = runBlocking {
    for (limit in listOf(1, 2, 4, 8)) {
      var consumed = 0
      var peak = 0
      val input = object : AbstractList<Int>() {
        override val size = 1000

        override fun get(index: Int): Int {
          peak = maxOf(peak, index + 1 - consumed)
          return index
        }
      }
      processInOrder(input, limit, { _, value -> value }) { value ->
        assertEquals(consumed++, value)
      }
      assertEquals(1000, consumed)
      assertEquals(limit, peak)
    }
  }

  @Test
  fun writerFailureCancelsPendingWork() = runBlocking {
    val started = CompletableDeferred<Unit>()
    val stopped = CompletableDeferred<Unit>()
    val failure = runCatching {
      withTimeout(5000) {
        processInOrder(listOf(1, 2), 2, { _, value ->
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
