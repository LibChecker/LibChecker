package com.absinthe.libchecker.domain.app.detail.presentation

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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
  fun aFailedStaticMatchRetriesFromTheSameInputAndClearsTheError() = runBlocking {
    val key = DetailLoadJobsState.Key.STATIC_LIBS
    val jobs = DetailLoadJobsState { _, _ -> }
    val results = mutableListOf<String>()
    var reads = 0
    var matches = 0
    jobs.readAndMatch(
      key = key,
      scope = this,
      hasData = false,
      read = { _: String? -> "library " + ++reads },
      match = {
        if (++matches == 1) error("catalog unavailable")
        it
      }
    ) { results.add(it) }
    jobs.awaitCurrentLoads()
    assertEquals(setOf(key), jobs.failures.value)
    jobs.refreshRules(this)
    jobs.awaitCurrentLoads()
    assertEquals(listOf("library 1"), results)
    assertEquals(1, reads)
    assertTrue(jobs.failures.value.isEmpty())
  }

  @Test
  fun ruleChangesKeepPendingReadsAndOnlyPublishTheNewestMatch() = runBlocking {
    val jobs = DetailLoadJobsState()
    val readStarted = CompletableDeferred<Unit>()
    val finishRead = CompletableDeferred<Unit>()
    val oldMatch = CompletableDeferred<Unit>()
    val releaseOld = CountDownLatch(1)
    val reads = AtomicInteger()
    val matches = AtomicInteger()
    val rows = mutableListOf<String>()
    coroutineScope {
      jobs.readAndMatch(
        key = DetailLoadJobsState.Key.DEX,
        scope = this,
        hasData = false,
        read = { _: String? ->
          reads.incrementAndGet()
          readStarted.complete(Unit)
          finishRead.await()
          "SDK"
        },
        match = { name ->
          val version = matches.incrementAndGet()
          if (version == 1) {
            oldMatch.complete(Unit)
            assertTrue(releaseOld.await(10, TimeUnit.SECONDS))
          }
          "$name $version"
        }
      ) { rows.add(it) }
      try {
        withTimeout(5000) { readStarted.await() }
        jobs.refreshRules(this)
        finishRead.complete(Unit)
        withTimeout(5000) { oldMatch.await() }
        jobs.refreshRules(this)
        withTimeout(5000) { jobs.awaitCurrentLoads() }
        assertEquals(listOf("SDK 2"), rows)
        jobs.cancelAll()
        jobs.refreshRules(this)
      } finally {
        releaseOld.countDown()
      }
    }
    assertEquals(1, reads.get())
    assertEquals(2, matches.get())
    assertEquals(listOf("SDK 2"), rows)
  }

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
