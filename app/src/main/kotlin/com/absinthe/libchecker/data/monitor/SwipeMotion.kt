package com.absinthe.libchecker.data.monitor

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot

// Critically damped spring. Preserve the release velocity across the handoff
// from finger tracking to animation, independent of the display refresh rate.
internal class SwipeMotion {
  var x = 0f
    private set
  var y = 0f
    private set
  var dismissing = false
    private set
  var settling = false
    private set
  private var vx = 0f
  private var vy = 0f
  private var endX = 0f
  private var endY = 0f
  private var pullingDown = false

  fun move(dx: Float, dy: Float, width: Float, height: Float) {
    settling = false
    // Follow both axes on upward swipes. Resist downward drags progressively.
    val resistance = 1f / (1f + dy.coerceAtLeast(0f) / height)
    pullingDown = dy > abs(dx)
    x = dx.coerceIn(-width, width) * resistance
    y = if (dy < 0f) dy.coerceAtLeast(-height) else dy * 0.12f * resistance
  }

  fun release(speedX: Float, speedY: Float, width: Float, height: Float, top: Float) {
    vx = speedX.coerceIn(-10 * width, 10 * width)
    vy = speedY.coerceIn(-14 * height, 14 * height)
    val distance = hypot(x, y).coerceAtLeast(1f)
    // Blend from the horizontal threshold to the upward one around 70° from vertical.
    val up = ((-y / distance - 0.18f) / 0.20f).coerceIn(0f, 1f)
    val threshold = width * 0.34f * (1f - up) + height * 0.27f * up
    val outwardSpeed = (x * vx + y * vy) / distance
    val projected = distance + outwardSpeed * 0.14f
    dismissing = !pullingDown && distance > height * 0.08f && projected > threshold

    // Extend the release direction until the overlay has faded past an edge.
    val extent = maxOf(abs(x) / width, -y / (top + height))
    val travel = if (dismissing) 1f / extent else 0f
    endX = x * travel
    endY = y * travel
    settling = true
  }

  fun advance(seconds: Float) {
    val rate = if (dismissing) 26f else 20f
    val decay = exp(-rate * seconds)
    val ax = vx + rate * (x - endX)
    val ay = vy + rate * (y - endY)
    x = endX + (x - endX + ax * seconds) * decay
    y = endY + (y - endY + ay * seconds) * decay
    vx = (vx - rate * ax * seconds) * decay
    vy = (vy - rate * ay * seconds) * decay
    if (abs(x - endX) + abs(y - endY) < 0.5f && abs(vx) + abs(vy) < 16f) {
      settling = false
      x = endX
      y = endY
    }
  }
}
