package com.absinthe.libchecker.data.monitor

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeMotionTest {
  private fun release(x: Float, y: Float, vx: Float = 0f, vy: Float = 0f) = SwipeMotion().apply {
    move(x, y, 600f, 240f)
    release(vx, vy, 600f, 240f, 160f)
  }

  @Test
  fun upwardArcDismissesOnWideCardsWithoutSnappingToAnAxis() {
    for (angle in -70..70) {
      val radians = Math.toRadians(angle.toDouble())
      val dx = 150f * sin(radians).toFloat()
      val dy = -150f * cos(radians).toFloat()
      val motion = SwipeMotion()
      motion.move(dx, dy, 960f, 246f)
      assertEquals(dx, motion.x, 0.01f)
      assertEquals(dy, motion.y, 0.01f)
      motion.release(0f, 0f, 960f, 246f, 167f)
      assertTrue("angle=$angle", motion.dismissing)
      motion.advance(0.05f)
      assertTrue(motion.y < dy)
      assertEquals(dx / dy, motion.x / motion.y, 0.001f)
    }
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
    val slow = release(60f, 0f, 180f)
    val fast = release(60f, 0f, 180f)
    repeat(9) { slow.advance(1f / 60) }
    repeat(18) { fast.advance(1f / 120) }
    assertEquals(slow.x, fast.x, 0.01f)
    assertTrue(fast.x in 0f..60f)
    repeat(120) { fast.advance(1f / 120) }
    assertFalse(fast.settling)
    assertEquals(0f, fast.x)
  }
}
