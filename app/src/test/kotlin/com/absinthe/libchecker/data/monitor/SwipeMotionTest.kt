package com.absinthe.libchecker.data.monitor

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeMotionTest {
  private fun centerShift(motion: SwipeMotion): Float {
    val width = 1080
    return motion.leftOffset(width) + width * (1f + motion.stretch) / 2 - width / 2f
  }

  private fun release(x: Float, y: Float, vx: Float = 0f, vy: Float = 0f) = SwipeMotion().apply {
    move(x, y, 600f, 240f)
    release(vx, vy, 600f, 240f, 160f)
  }

  @Test
  fun upwardArcStaysCenteredDuringDragAndDismissal() {
    for (angle in -70..70) {
      val radians = Math.toRadians(angle.toDouble())
      val dx = 150f * sin(radians).toFloat()
      val dy = -150f * cos(radians).toFloat()
      val motion = SwipeMotion()
      motion.move(dx, dy, 960f, 246f)
      assertEquals(0f, centerShift(motion), 0.01f)
      assertEquals(dy, motion.y, 0.01f)
      motion.release(0f, 0f, 960f, 246f, 167f)
      assertTrue("angle=$angle", motion.dismissing)
      motion.advance(0.05f)
      assertTrue(motion.y < dy)
      assertEquals(0f, centerShift(motion), 0.001f)
    }
  }

  @Test
  fun diagonalStretchIsSymmetricBoundedAndRelaxesWhileExiting() {
    assertEquals(0f, release(0f, -120f).stretch)
    val left = release(-120f, -120f, -1200f, -350f)
    val right = release(120f, -120f, 1200f, -350f)
    assertTrue(right.stretch > 0f)
    assertEquals(left.stretch, right.stretch)
    assertTrue(release(999f, -120f).stretch <= 0.04f)
    repeat(60) {
      val before = right.stretch
      val y = right.y
      right.advance(1f / 120)
      assertTrue(right.stretch <= before)
      assertTrue(right.y <= y)
      assertEquals(0f, centerShift(right), 0.001f)
    }
    assertEquals(0f, right.stretch)
    assertEquals(-400f, right.y)
  }

  @Test
  fun horizontalDragStretchesThenReboundsOrExitsVertically() {
    val short = release(60f, 0f)
    val long = release(-260f, 0f)
    assertTrue(short.stretch > 0f)
    assertTrue(long.stretch > short.stretch)
    assertTrue(long.stretch <= 0.04f)
    assertEquals(long.stretch, release(260f, 0f).stretch)
    assertFalse(short.dismissing)
    assertTrue(long.dismissing)
    assertEquals(0f, long.y)
    assertEquals(0f, centerShift(long), 0.001f)
    long.advance(0.05f)
    assertTrue(long.y < 0f)
    assertEquals(0f, centerShift(long), 0.001f)
    repeat(60) { short.advance(1f / 60) }
    assertEquals(0f, short.stretch)
    assertEquals(0f, short.y)
  }

  @Test
  fun diagonalFlickUsesOutwardVelocityAndRejectsPullBack() {
    assertTrue(release(40f, -28f, 580f, -410f).dismissing)
    assertFalse(release(40f, -28f).dismissing)
    assertFalse(release(98f, -78f, -650f, 490f).dismissing)
    assertFalse(release(80f, 120f, 1400f, 1800f).dismissing)
    assertFalse(release(10f, -10f, 2000f, -2000f).dismissing)
    assertFalse(release(130f, -8f).dismissing)
  }

  @Test
  fun allowsEitherSideAndUpButResistsDownwardPulls() {
    assertTrue(release(270f, 20f).dismissing)
    assertTrue(release(-270f, 20f).dismissing)
    assertTrue(release(0f, -100f).dismissing)
    assertFalse(release(0f, 120f, vy = 1200f).dismissing)
    assertFalse(release(10f, -4f, vx = 3000f).dismissing)
  }

  @Test
  fun flickDismissesAndReversalCancels() {
    assertTrue(release(50f, 0f, 1600f).dismissing)
    assertTrue(release(0f, -32f, vy = -800f).dismissing)
    assertFalse(release(-260f, 0f, 1200f).dismissing)
  }

  @Test
  fun springIsFrameRateIndependentAndComesToRest() {
    val slow = release(60f, -20f, 180f)
    val fast = release(60f, -20f, 180f)
    repeat(9) { slow.advance(1f / 60) }
    repeat(18) { fast.advance(1f / 120) }
    assertEquals(slow.stretch, fast.stretch, 0.00001f)
    assertEquals(slow.y, fast.y, 0.01f)
    assertTrue(fast.stretch > 0f)
    repeat(120) { fast.advance(1f / 120) }
    assertFalse(fast.settling)
    assertEquals(0f, fast.stretch)
    assertEquals(0f, fast.y)
  }
}
