package com.absinthe.libchecker.utils

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SuspendTraceInstrumentedTest {
  // The Perfetto trace should have three closed slices, including two overlapping calls.
  @Test
  fun overlappingSectionsPreserveCancellationAndFailure() = runBlocking {
    withTimeout(5000) {
      val entered = CompletableDeferred<Unit>()
      val job = launch(Dispatchers.IO) {
        traceSuspendSection("LC Probe overlap") {
          entered.complete(Unit)
          awaitCancellation()
        }
      }
      entered.await()
      val result = traceSuspendSection("LC Probe overlap") {
        withContext(Dispatchers.Main) { 42 }
      }
      assertEquals(42, result)
      job.cancelAndJoin()
      assertTrue(job.isCancelled)
      val failure = runCatching { traceSuspendSection("LC Probe failure") { error("expected") } }.exceptionOrNull()
      assertEquals("expected", failure?.message)
    }
  }
}
