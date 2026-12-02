package com.absinthe.libchecker.domain.app.detail.ui.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.TypefaceCompat
import androidx.core.view.ViewCompat
import com.absinthe.libchecker.R
import com.absinthe.libchecker.utils.extensions.dpToDimensionPixelSize
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.google.android.material.R as MaterialR
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

internal class AppBundleSizeChart(context: Context) : FrameLayout(context) {

  private val ring = RectF()
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
  private val trackColor = context.getColorByAttr(MaterialR.attr.colorSurfaceContainerHighest)
  private val label = context.getString(R.string.app_bundle_total_size)
  private var rows: List<AppBundleFileRow> = emptyList()
  private val total = TextView(context).apply {
    gravity = Gravity.CENTER
    maxLines = 1
    setTextAppearance(context.getResourceIdByAttr(MaterialR.attr.textAppearanceHeadlineMedium))
    includeFontPadding = false
    typeface = TypefaceCompat.create(context, typeface, 500, false)
    setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurface))
  }
  private val caption = TextView(context).apply {
    text = label
    gravity = Gravity.CENTER
    maxLines = 1
    includeFontPadding = false
    setTextAppearance(context.getResourceIdByAttr(MaterialR.attr.textAppearanceBodyMedium))
    setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurfaceVariant))
  }
  private val totalTextSize = total.textSize
  private val captionTextSize = caption.textSize
  private val center = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
    gravity = Gravity.CENTER
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    addView(total, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    addView(caption, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = context.dpToDimensionPixelSize(3) })
  }

  init {
    setWillNotDraw(false)
    ViewCompat.setScreenReaderFocusable(this, true)
    addView(center, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
  }

  fun bind(totalSize: String, rows: List<AppBundleFileRow>) {
    this.rows = rows
    total.text = totalSize
    contentDescription = "$label, $totalSize"
    invalidate()
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    // Increase the diameter with the user's font size while respecting the available sheet width.
    val diameter = (context.dpToDimensionPixelSize(156) * resources.configuration.fontScale.coerceIn(1f, 1.6f)).roundToInt()
    val width = resolveSize(diameter, widthMeasureSpec)
    val side = min(width, resolveSize(diameter, heightMeasureSpec))
    val labelWidth = (side * 0.67f).toInt()
    center.layoutParams.width = labelWidth
    total.fitCenterText(totalTextSize, labelWidth, side * 0.29f)
    caption.fitCenterText(captionTextSize, labelWidth, side * 0.17f)
    super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY))
  }

  private fun TextView.fitCenterText(preferredSize: Float, width: Int, height: Float) {
    if (width <= 0 || height <= 0 || text.isEmpty()) return
    val textPaint = this.paint
    val textWidth = textPaint.measureText(text, 0, text.length).coerceAtLeast(1f)
    val textHeight = (textPaint.descent() - textPaint.ascent()).coerceAtLeast(1f)
    val size = minOf(preferredSize, textSize * width / textWidth, textSize * height / textHeight)
    if (abs(textSize - size) > 0.1f) setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
  }

  override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
    super.onSizeChanged(width, height, oldWidth, oldHeight)
    val side = min(width, height)
    paint.strokeWidth = side * 0.14f
    val inset = paint.strokeWidth / 2
    val left = (width - side) / 2f
    ring.set(left + inset, inset, left + side - inset, side - inset)
  }

  override fun onDraw(canvas: Canvas) {
    super.onDraw(canvas)
    if (rows.none { it.item.fraction > 0.0 }) {
      paint.color = trackColor
      canvas.drawArc(ring, -90f, 360f, false, paint)
      return
    }
    var start = -90.0
    val separator = if (ring.width() > 0f) Math.toDegrees((2f * context.dpToDimensionPixelSize(1) / ring.width()).toDouble()) else 0.0
    for (row in rows) {
      val sweep = 360.0 * row.item.fraction
      if (sweep <= 0) continue
      val gap = if (row.item.fraction >= 1.0) 0.0 else min(separator, sweep * 0.2)
      paint.color = row.color
      canvas.drawArc(ring, (start + gap / 2).toFloat(), (sweep - gap).toFloat(), false, paint)
      start += sweep
    }
  }
}
