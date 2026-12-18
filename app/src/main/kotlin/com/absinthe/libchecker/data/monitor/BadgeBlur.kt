package com.absinthe.libchecker.data.monitor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import kotlin.math.roundToInt

@RequiresApi(Build.VERSION_CODES.S)
internal class BadgeBlur {
  private val outgoing = RenderNode("Previous badge content")
  private val incoming = RenderNode("Next badge content")
  private val effect = RenderEffect.createBlurEffect(RADIUS, RADIUS, Shader.TileMode.DECAL)
  private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
  private var from: Bitmap? = null
  private var to: Bitmap? = null

  fun draw(canvas: Canvas, old: Bitmap, next: Bitmap, start: Int, progress: Float) {
    if (from !== old || to !== next || !outgoing.hasDisplayList() || !incoming.hasDisplayList()) {
      record(outgoing, old, start)
      record(incoming, next, start)
      from = old
      to = next
    }
    // Animate opacity instead of compiling new blur kernels on the first transition.
    val strength = 4f * progress * (1f - progress)
    val mix = ((progress - 0.36f) / 0.28f).coerceIn(0f, 1f)
    paint.alpha = (255 * (1f - strength)).roundToInt()
    canvas.drawBitmap(if (progress < 0.5f) old else next, 0f, 0f, paint)
    canvas.translate(0f, start.toFloat())
    canvas.scale(SAMPLE, SAMPLE)
    if (mix < 1f) {
      outgoing.setAlpha(strength * (1f - mix))
      canvas.drawRenderNode(outgoing)
    }
    if (mix > 0f) {
      incoming.setAlpha(strength * mix)
      canvas.drawRenderNode(incoming)
    }
  }

  private fun record(node: RenderNode, bitmap: Bitmap, start: Int) {
    node.setPosition(0, 0, (bitmap.width + 3) / 4, (bitmap.height - start + 3) / 4)
    val canvas = node.beginRecording()
    try {
      canvas.scale(1 / SAMPLE, 1 / SAMPLE)
      paint.alpha = 255
      canvas.drawBitmap(bitmap, 0f, -start.toFloat(), paint)
    } finally {
      node.endRecording()
    }
    node.setRenderEffect(effect)
  }

  fun clear() {
    if (from == null && to == null) return
    outgoing.discardDisplayList()
    incoming.discardDisplayList()
    from = null
    to = null
  }

  private companion object {
    const val SAMPLE = 4f

    const val RADIUS = 32f / SAMPLE
  }
}
