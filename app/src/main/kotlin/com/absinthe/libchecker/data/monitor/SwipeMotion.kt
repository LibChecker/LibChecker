package com.absinthe.libchecker.data.monitor

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot

// Critically damped spring. Preserve the release velocity across the handoff
// from finger tracking to animation, independent of the display refresh rate.
internal class SwipeMotion {
  private var dragX = 0f
  var stretch = 0f
    private set

  fun leftOffset(layerWidth: Int) = -layerWidth * stretch / 2f

  var y = 0f
    private set
  var dismissing = false
    private set
  var settling = false
    private set
  private var stretchVelocity = 0f
  private var vy = 0f
  private var endY = 0f
  private var pullingDown = false

  fun move(dx: Float, dy: Float, width: Float, height: Float) {
    settling = false
    // Keep both axes for recognition, but only translate the card vertically.
    val resistance = 1f / (1f + dy.coerceAtLeast(0f) / height)
    pullingDown = dy > abs(dx)
    dragX = dx.coerceIn(-width, width) * resistance
    stretchVelocity = 0f
    // Even a purely horizontal swipe needs feedback before the upward exit.
    val horizontal = (abs(dragX) / width * 0.16f).coerceAtMost(0.04f)
    stretch = horizontal * (1f - dy / (height * 0.24f)).coerceIn(0f, 1f)
    y = if (dy < 0f) dy.coerceAtLeast(-height) else dy * 0.12f * resistance
  }

  fun release(speedX: Float, speedY: Float, width: Float, height: Float, top: Float) {
    val vx = speedX.coerceIn(-10 * width, 10 * width)
    vy = speedY.coerceIn(-14 * height, 14 * height)
    val distance = hypot(dragX, y).coerceAtLeast(1f)
    // Blend from the horizontal threshold to the upward one around 70° from vertical.
    val up = ((-y / distance - 0.18f) / 0.20f).coerceIn(0f, 1f)
    val threshold = width * 0.34f * (1f - up) + height * 0.27f * up
    val outwardSpeed = (dragX * vx + y * vy) / distance
    val projected = distance + outwardSpeed * 0.14f
    dismissing = !pullingDown && distance > height * 0.08f && projected > threshold

    endY = if (dismissing) -(top + height) else 0f
    if (dismissing) vy = -outwardSpeed.coerceIn(0f, 14f * height)
    settling = true
  }

  fun advance(seconds: Float) {
    val rate = if (dismissing) 26f else 20f
    val decay = exp(-rate * seconds)
    val ax = stretchVelocity + rate * stretch
    val ay = vy + rate * (y - endY)
    stretch = (stretch + ax * seconds) * decay
    y = endY + (y - endY + ay * seconds) * decay
    stretchVelocity = (stretchVelocity - rate * ax * seconds) * decay
    vy = (vy - rate * ay * seconds) * decay
    if (stretch < 0.0005f && abs(y - endY) < 0.5f && abs(vy) < 16f) {
      settling = false
      stretch = 0f
      y = endY
    }
  }
}
