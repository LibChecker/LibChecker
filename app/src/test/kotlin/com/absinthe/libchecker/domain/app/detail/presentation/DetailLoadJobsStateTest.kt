package com.absinthe.libchecker.domain.app.detail.presentation

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailLoadJobsStateTest {
  @Test
  fun lateParentReadCannotOverwriteTheChildResult() = runBlocking {
    val jobs = DetailLoadJobsState()
    val started = CompletableDeferred<Unit>()
    val releaseParent = CountDownLatch(1)
    val results = mutableListOf<String>()
    coroutineScope {
      jobs.launchIfNeeded(DetailLoadJobsState.Key.PERMISSIONS, this, false, load = {
        started.complete(Unit)
        assertTrue(releaseParent.await(10, TimeUnit.SECONDS))
        "parent permissions"
      }) { results.add(it) }
      try {
        withTimeout(5000) { started.await() }
        jobs.cancelAll()
        jobs.launchIfNeeded(DetailLoadJobsState.Key.PERMISSIONS, this, false, load = { "split permissions" }) { results.add(it) }
        jobs.awaitCurrentLoads()
      } finally {
        releaseParent.countDown()
      }
    }
    assertEquals(listOf("split permissions"), results)
  }
}
