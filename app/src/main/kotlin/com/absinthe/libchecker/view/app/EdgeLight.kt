package com.absinthe.libchecker.view.app

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import android.view.animation.LinearInterpolator
import androidx.core.animation.doOnEnd
import androidx.core.graphics.withSave
import kotlin.math.roundToInt

/** A broad reflection from just outside the screen. The second coordinate controls
 * how far the light reaches into the app bar as its center follows the curve.
 */
internal class EdgeLight(color: Int, private val bottom: Boolean, private val keyboardInset: () -> Int) {
  private val path = PathMeasure(
    Path().apply {
      moveTo(0.405f, 0.13f)
      cubicTo(0.45f, 0.28f, 0.59f, 0.46f, 0.58f, 0.32f)
      cubicTo(0.57f, 0.18f, 0.53f, 0.14f, 0.486f, 0.19f)
    },
    false
  )
  private val position = FloatArray(2)
  private val matrix = Matrix()
  private val gradient = RadialGradient(
    0f,
    0f,
    1f,
    intArrayOf(color, color and 0x33FFFFFF, color and 0x00FFFFFF),
    floatArrayOf(0f, 0.63f, 1f),
    Shader.TileMode.CLAMP
  )
  private val paint = Paint(Paint.DITHER_FLAG).apply { shader = gradient }
  private val animator = ValueAnimator.ofFloat(0f, 2650f)

  fun start(host: View, finished: () -> Unit) {
    animator.duration = 2650L
    animator.interpolator = LinearInterpolator()
    animator.addUpdateListener { host.invalidate() }
    animator.doOnEnd {
      finished()
      host.invalidate()
    }
    animator.start()
  }

  fun cancel() = animator.cancel()

  fun draw(canvas: Canvas, width: Int, height: Int, barHeight: Int) {
    if (barHeight <= 0 || width <= 0) return
    val time = animator.animatedFraction * animator.duration
    val intensity = smooth(time / 510f) * (1f - smooth((time - 1640f) / 1010f))
    canvas.withSave {
      if (bottom) {
        translate(0f, (height - keyboardInset()).toFloat())
        scale(1f, -1f)
      }
      // The softer, wider reflection follows the moving crest by 150 ms.
      drawWash(this, width, barHeight, time - 150f, 1.12f, 86f * intensity)
      drawWash(this, width, barHeight, time, 0.72f, 164f * intensity)
    }
  }

  private fun drawWash(canvas: Canvas, width: Int, height: Int, time: Float, radius: Float, alpha: Float) {
    path.getPosTan(path.length * smooth(time / 2330f), position, null)
    val reach = height * (1.16f + position[1])
    matrix.setScale(width * radius, reach)
    matrix.postTranslate(width * position[0], -height * 0.16f)
    gradient.setLocalMatrix(matrix)
    paint.alpha = alpha.roundToInt()
    canvas.drawRect(0f, 0f, width.toFloat(), reach, paint)
  }

  private fun smooth(value: Float): Float {
    val t = value.coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
  }
}
