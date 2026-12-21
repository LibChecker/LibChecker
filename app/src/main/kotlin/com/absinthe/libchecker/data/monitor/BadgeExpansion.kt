package com.absinthe.libchecker.data.monitor

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Picture
import com.absinthe.libchecker.services.ComponentBadge
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.view.drawable.setG2Shape
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt

internal class BadgeExpansion {
  private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xffd9f2ff.toInt() }
  private val arrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = 2.dp.toFloat()
    strokeCap = Paint.Cap.ROUND
    strokeJoin = Paint.Join.ROUND
  }
  private val chevron = Path().apply {
    moveTo(-5.dp.toFloat(), -2.dp.toFloat())
    lineTo(0f, 3.dp.toFloat())
    lineTo(5.dp.toFloat(), -2.dp.toFloat())
  }
  private var rows = emptyList<Picture>()
  private var visible = 0
  private var offset = 0f
  private var scrollStart = 0f
  private var scrolling: Boolean? = null
  private var expanded = false
  private var elapsed = 0f
  private var velocity = 0f
  var fraction = 0f
    private set
  var enabled = false
    private set
  private val target get() = if (expanded) 1f else 0f
  val animating get() = fraction != target
  val visibleHeight get() = extension.roundToInt()

  fun hitsButton(bottomFraction: Float, height: Int): Boolean = enabled && height > 0 && bottomFraction in 0f..1f && bottomFraction * height <= 48.dp

  private val extension get() = visible * 48.dp * fraction
  private val pull get() = 4f * fraction * (1f - fraction)

  fun reset(show: Boolean) {
    enabled = show
    elapsed = 0f
    velocity = 0f
    fraction = 0f
    expanded = false
    rows = emptyList()
    visible = 0
    offset = 0f
    scrolling = null
  }

  fun resize(items: List<Picture>, count: Int) {
    expanded = count > 0
    elapsed = 0f
    if (expanded && rows.isEmpty()) {
      rows = items
      visible = count
      offset = 0f
    }
    scrolling = null
  }

  fun advance(millis: Float) {
    if (!animating || millis <= 0f) return
    val duration = if (expanded) 420f else 360f
    elapsed += millis
    if (elapsed >= duration) {
      fraction = target
    } else {
      // Exact critically damped step. Retain velocity when retargeting mid-flight.
      // After 9.5 time constants, less than 0.1% of the original travel remains.
      val rate = 9.5f / duration
      val displacement = fraction - target
      val slope = velocity + rate * displacement
      val decay = exp(-rate * millis)
      fraction = (target + (displacement + slope * millis) * decay).coerceIn(0f, 1f)
      velocity = (velocity - rate * slope * millis) * decay
    }
    if (!animating) {
      velocity = 0f
      if (!expanded) reset(enabled)
    }
  }

  // Lock the axis on the first move beyond touch slop. Horizontal flings still dismiss.
  fun scroll(dx: Float, dy: Float, released: Boolean): Boolean {
    if (!expanded || animating || rows.size <= visible) return false
    if (scrolling == null) {
      scrolling = abs(dy) > abs(dx)
      scrollStart = offset
    }
    val consume = scrolling == true
    if (consume) offset = (scrollStart - dy).coerceIn(0f, (rows.size - visible) * 48.dp.toFloat())
    if (released) scrolling = null
    return consume
  }

  fun outline(path: Path, x: Float, halfWidth: Float, top: Float, bottom: Float, radius: Float) {
    // Stretch the shoulders while keeping the lower edge level in both directions.
    val stretch = 4.dp * pull
    path.setG2Shape(
      x - halfWidth - stretch,
      top,
      x + halfWidth + stretch,
      bottom + extension,
      radius + 9.dp * pull,
      rightCornerRadius = radius + 13.dp * pull
    )
  }

  fun draw(canvas: Canvas, x: Float, y: Float, width: Float, height: Float, zoom: Float, opacity: Float, footer: Float) {
    canvas.save()
    canvas.translate(x, y)
    canvas.scale(zoom, zoom)
    canvas.translate(-width / 2, -height / 2)
    if (extension > 0f) {
      val start = height - 7.dp
      val step = 48.dp.toFloat()
      val first = (offset / step).toInt()
      canvas.save()
      canvas.clipRect(0f, start, width, start + extension)
      for (index in first until min(rows.size, first + visible + 1)) {
        canvas.save()
        canvas.translate(0f, start + index * step - offset)
        canvas.drawPicture(rows[index])
        canvas.restore()
      }
      canvas.restore()
      if (rows.size > visible) {
        val track = extension
        val thumb = track * visible / rows.size
        val position = start + offset / step * track / rows.size
        canvas.drawRoundRect(width - 7.dp, position, width - 5.dp, position + thumb, 1.dp.toFloat(), 1.dp.toFloat(), fill)
      }
    }
    // Keep the chip and measurement in the same column as on a single badge.
    val reveal = (footer / ComponentBadge.BUTTON_SPACE).coerceIn(0f, 1f)
    canvas.translate(width - 32.dp, height + 10.dp * reveal + extension)
    canvas.scale(reveal, reveal)
    fill.alpha = (opacity * 255).toInt()
    arrow.alpha = fill.alpha
    canvas.drawCircle(0f, 0f, 14.dp.toFloat(), fill)
    canvas.rotate(180f * fraction)
    canvas.drawPath(chevron, arrow)
    canvas.restore()
  }
}
