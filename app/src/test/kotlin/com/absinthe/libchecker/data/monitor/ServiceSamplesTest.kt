package com.absinthe.libchecker.data.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceSamplesTest {
  private val queue = mutableListOf<Pair<Runnable, Long>>()
  private var samples = 0
  private var success = true
  private var duringRead: () -> Unit = {}
  private val scheduler = ServiceSamples(
    post = { task, delay -> queue.add(task to delay) },
    remove = { task -> queue.removeAll { it.first === task } },
    sample = {
      samples++
      duringRead()
      success
    }
  )

  private fun runNext(expectedDelay: Long) {
    val next = queue.minBy { it.second }
    assertEquals(expectedDelay, next.second)
    queue.remove(next)
    next.first.run()
  }

  @Test
  fun burstMovesTheTimerForwardAndKeepsOneFollowUpForEventsDuringRead() {
    scheduler.request()
    assertTrue(queue.isEmpty())
    scheduler.start()
    runNext(0)
    runNext(500)
    repeat(100) { scheduler.request() }
    assertEquals(1, queue.count { it.second == 0L })
    duringRead = { repeat(100) { scheduler.request() } }
    runNext(0)
    duringRead = {}
    runNext(0)
    assertEquals(4, samples)
    assertEquals(500L, queue.single().second)
  }

  @Test
  fun queuedTimerRacingWithEventDoesNotDoubleSampleOrSurviveScreenOff() {
    scheduler.start()
    runNext(0)
    val timer = queue.removeAt(0).first
    scheduler.request()
    timer.run()
    assertEquals(500L, queue.single().second)
    scheduler.stop()
    timer.run()
    scheduler.request()
    assertEquals(2, samples)
    assertTrue(queue.isEmpty())
    scheduler.start()
    success = false
    duringRead = scheduler::request
    runNext(0)
    scheduler.request()
    assertTrue(queue.isEmpty())
  }
}
