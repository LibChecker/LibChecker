package com.absinthe.libchecker.services

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorPresentationTest {
  @Test
  fun pendingCollapseStillBlocksContentReplacementUntilApplied() {
    val reading = BadgeReading()
    assertTrue(reading.beginToggle())
    reading.applied()
    assertFalse(reading.beginToggle())
    // A second DOWN arrives while the worker is still checking the screen.
    assertFalse(reading.canInterruptDrawing(waitingToResume = false))
    reading.applied()
    assertFalse(reading.canInterruptDrawing(waitingToResume = true))
    assertTrue(reading.canInterruptDrawing(waitingToResume = false))
    assertFalse(reading.pinned)
    assertTrue(reading.beginToggle())
  }

  @Test
  fun aSecondToggleReversesPendingCollapseAndResetUnpins() {
    val reading = BadgeReading()
    reading.beginToggle()
    reading.applied()
    assertFalse(reading.beginToggle())
    assertTrue(reading.beginToggle())
    reading.applied()
    assertTrue(reading.pinned)
    reading.reset()
    assertFalse(reading.pinned)
    assertTrue(reading.beginToggle())
  }

  @Test
  fun repeatedEventRenewsTheNextHoldWithoutRedrawing() {
    val hold = BadgeHold()
    hold.reset(3000)
    hold.begin()
    hold.confirm(2500)
    assertEquals(500L, hold.end(3300))
    hold.reuse(6100)
    hold.begin()
    hold.confirm(4500)
    assertEquals(1600L, hold.end(7000))
  }

  @Test
  fun holdingPreservesOnlyTheUnspentLifetimeAcrossRepeatedPresses() {
    val hold = BadgeHold()
    hold.reset(3000)
    hold.begin()
    hold.confirm(900)
    assertEquals(2100L, hold.end(6500))
    hold.reuse(3000)
    hold.begin()
    hold.confirm(7200)
    assertEquals(1400L, hold.end(11000))
    assertFalse(hold.down)
  }

  @Test
  fun tapDoesNotExtendLifetimeAndResetDropsAHeldCard() {
    val hold = BadgeHold()
    hold.reset(3000)
    hold.begin()
    assertEquals(0L, hold.end(300))
    hold.begin()
    hold.confirm(800)
    hold.reset(0)
    assertFalse(hold.down)
    assertEquals(0L, hold.end(5000))
    hold.begin()
    hold.confirm(5100)
    assertEquals(0L, hold.end(9000))
  }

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
