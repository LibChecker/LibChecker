package com.absinthe.libchecker.services

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorPresentationTest {
  @Test
  fun aQueuedEventCannotCrossAResetButANewStartCan() {
    val window = TransientWindow<String>()
    val visible = window.capture("service", 100)
    val queued = window.capture("provider", 110)
    window.remember(visible)
    assertFalse(window.accepts(window.capture("service", 120), 130))
    window.reset()
    assertFalse(window.accepts(queued, 150))
    assertTrue(window.accepts(window.capture("service", 160), 170))
  }

  @Test
  fun queueAndLookupTimeConsumeTheOriginalLifetime() {
    val window = TransientWindow<String>()
    val queued = window.capture("service", 500)
    assertTrue(window.accepts(queued, 3499))
    assertFalse(window.accepts(queued, 3500))
    assertFalse(window.accepts(queued, 6400))
  }
}
