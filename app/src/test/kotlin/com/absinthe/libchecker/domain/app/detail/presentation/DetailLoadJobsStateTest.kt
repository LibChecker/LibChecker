package com.absinthe.libchecker.domain.app.detail.presentation

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailLoadJobsStateTest {
  @Test
  fun sharedComponentReadRunsOnceAndFailureCanBeRetried() = runBlocking {
    val key = DetailLoadJobsState.Key.COMPONENTS
    val failed = mutableListOf<DetailLoadJobsState.Key>()
    val jobs = DetailLoadJobsState { type, _ -> failed.add(type) }
    val results = mutableListOf<String>()
    repeat(4) {
      jobs.launchIfNeeded<String>(key, this, false, load = { error("unavailable") }) { results.add(it) }
    }
    jobs.awaitCurrentLoads()
    assertEquals(listOf(key), failed)
    assertTrue(results.isEmpty())
    assertEquals(setOf(key), jobs.failures.value)
    jobs.launchIfNeeded(key, this, false, load = { "retry" }) { results.add(it) }
    jobs.awaitCurrentLoads()
    assertEquals(listOf("retry"), results)
    assertTrue(jobs.failures.value.isEmpty())
  }

  @Test
  fun cancelledReadCannotPublishEvenWithoutADispatcherHandoff() = runBlocking(Dispatchers.Unconfined) {
    val jobs = DetailLoadJobsState()
    val results = mutableListOf<String>()
    jobs.launchIfNeeded(DetailLoadJobsState.Key.DEX, this, false, Dispatchers.Unconfined, load = {
      currentCoroutineContext().cancel()
      "stale"
    }) { results.add(it) }
    jobs.awaitCurrentLoads()
    assertTrue(results.isEmpty())
    assertTrue(jobs.failures.value.isEmpty())
  }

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
