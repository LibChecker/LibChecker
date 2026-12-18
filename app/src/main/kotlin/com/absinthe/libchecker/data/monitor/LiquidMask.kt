package com.absinthe.libchecker.data.monitor

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.ceil
import kotlin.math.floor

// Only the two silhouettes enter the blur pass. Reconstruct the edge after
// upsampling so the text, icons and underlying app never get blurred.
internal class LiquidMask(width: Int, height: Int, private val r: Float) {
  private val buffer = Bitmap.createBitmap((width + 2) / 3, (height + 2) / 3, Bitmap.Config.ARGB_8888)
  private val mask = Canvas(buffer).apply { scale(1f / 3, 1f / 3) }
  private val bounds = RectF()
  private val source = Rect()
  private val center = width / 2f
  private val outline = Path()
  private val blur = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.BLACK
    maskFilter = BlurMaskFilter(r * 0.64f, BlurMaskFilter.Blur.NORMAL)
  }
  private val threshold = Paint(Paint.FILTER_BITMAP_FLAG).apply {
    colorFilter = ColorMatrixColorFilter(
      floatArrayOf(
        0f, 0f, 0f, 0f, 0f,
        0f, 0f, 0f, 0f, 0f,
        0f, 0f, 0f, 0f, 0f,
        0f, 0f, 0f, 30f, -3650f
      )
    )
  }

  fun draw(canvas: Canvas, anchor: RectF, body: Path, halfHeight: Float, top: Float, pull: Float) {
    mask.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
    val x = center
    val cy = anchor.centerY()
    // As in Telegram's ProfileGooeyView, extend the two facing edges
    // independently. Only their blurred alpha fields form the connection.
    val separation = ((top + halfHeight - cy) / (2.2f * r)).coerceIn(0f, 1f)
    val reach = r * 1.26f * pull * separation
    val lip = r * 0.89f
    val w = anchor.width() / 2
    outline.rewind()
    outline.addRoundRect(x - w, cy - lip, x + w, cy + lip, lip, lip, Path.Direction.CW)
    outline.moveTo(x + reach / 2, cy)
    outline.lineTo(x, cy + lip + reach)
    outline.lineTo(x - reach / 2, cy)
    outline.close()
    blur.alpha = (255 * (pull * 3f).coerceAtMost(1f)).toInt()
    mask.drawPath(outline, blur)

    val shoulder = top + halfHeight * 0.30f
    outline.set(body)
    outline.moveTo(x - halfHeight, shoulder)
    outline.lineTo(x, top - reach * 0.25f)
    outline.lineTo(x + halfHeight, shoulder)
    outline.close()
    blur.alpha = 255
    mask.drawPath(outline, blur)
    // Restrict the color filter to the moving silhouettes, especially in landscape.
    body.computeBounds(bounds, true)
    bounds.union(x - w, anchor.top, x + w, anchor.bottom)
    source.set(
      floor(bounds.left / 3).toInt() - 2,
      floor(bounds.top / 3).toInt() - 2,
      ceil(bounds.right / 3).toInt() + 2,
      ceil(bounds.bottom / 3).toInt() + 2
    )
    if (!source.intersect(0, 0, buffer.width, buffer.height)) return
    bounds.set(source.left * 3f, source.top * 3f, source.right * 3f, source.bottom * 3f)
    canvas.drawBitmap(buffer, source, bounds, threshold)
  }
}
