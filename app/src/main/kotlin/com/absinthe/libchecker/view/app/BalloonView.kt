package com.absinthe.libchecker.view.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.extensions.dpToDimension
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.view.drawable.setG2Shape
import kotlin.math.roundToInt

internal class BalloonView(context: Context) : FrameLayout(context) {
  private val path = Path()
  private val tailTransform = Matrix()
  private val radius = context.dpToDimension(20f)
  private val tailHeight = context.dpToDimension(8f)
  private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color = context.getColorByAttr(com.google.android.material.R.attr.colorSurfaceContainerHigh)
  }
  private var dropPaint: Paint? = null
  var dropHighlight = 0f
    set(value) {
      field = value
      if (value > 0f && dropPaint == null) {
        dropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
          color = context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
        }
      }
      dropPaint?.alpha = (20f * value).roundToInt()
      invalidate()
    }
  var tailCenter = 0f
    set(value) {
      field = value
      updatePath()
    }
  var tailEdge = Gravity.BOTTOM
    set(value) {
      if (field == value) return
      field = value
      setPadding(
        if (value == Gravity.LEFT) tailHeight.roundToInt() else 0,
        if (value == Gravity.TOP) tailHeight.roundToInt() else 0,
        if (value == Gravity.RIGHT) tailHeight.roundToInt() else 0,
        if (value == Gravity.BOTTOM) tailHeight.roundToInt() else 0
      )
      updatePath()
    }

  init {
    setWillNotDraw(false)
    setPadding(0, 0, 0, tailHeight.roundToInt())
    elevation = context.dpToDimension(12f)
    outlineProvider = object : ViewOutlineProvider() {
      override fun getOutline(view: View, outline: Outline) {
        if (OsUtils.atLeastR()) {
          outline.setPath(path)
        } else {
          outline.setRoundRect(paddingLeft, paddingTop, width - paddingRight, height - paddingBottom, radius)
        }
      }
    }
  }

  override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
    updatePath()
  }

  private fun updatePath() {
    val w = width.toFloat()
    val h = height.toFloat()
    if (w <= 0f || h <= 0f) return
    if (tailEdge == Gravity.BOTTOM || tailEdge == Gravity.TOP) {
      val top = tailEdge == Gravity.TOP
      path.setG2Shape(0f, 0f, w, h - tailHeight, radius, if (top) w - tailCenter else tailCenter, radius * 1.8f, tailHeight)
      if (top) {
        tailTransform.setRotate(180f)
        tailTransform.postTranslate(w, h)
        path.transform(tailTransform)
      }
      pivotX = tailCenter.coerceIn(0f, w)
      pivotY = if (top) 0f else h
    } else {
      // Rotate the existing continuous curve rather than drawing a separate side pointer.
      val left = tailEdge == Gravity.LEFT
      path.setG2Shape(0f, 0f, height.toFloat(), width - tailHeight, radius, if (left) tailCenter else height - tailCenter, radius * 1.8f, tailHeight)
      tailTransform.setRotate(if (left) 90f else -90f)
      tailTransform.postTranslate(if (left) width.toFloat() else 0f, if (left) 0f else height.toFloat())
      path.transform(tailTransform)
      pivotX = if (left) 0f else width.toFloat()
      pivotY = tailCenter.coerceIn(0f, height.toFloat())
    }
    invalidateOutline()
    invalidate()
  }

  fun applyProgress(value: Float) {
    alpha = value
    scaleX = .96f + .04f * value
    scaleY = scaleX
    val offset = tailHeight.roundToInt() * (1f - value)
    translationX = when (tailEdge) {
      Gravity.LEFT -> -offset
      Gravity.RIGHT -> offset
      else -> 0f
    }
    translationY = when (tailEdge) {
      Gravity.TOP -> -offset
      Gravity.BOTTOM -> offset
      else -> 0f
    }
  }

  override fun onDraw(canvas: Canvas) {
    canvas.drawPath(path, paint)
    val highlight = dropPaint
    if (highlight != null && highlight.alpha > 0) canvas.drawPath(path, highlight)
  }

  override fun dispatchDraw(canvas: Canvas) {
    val checkpoint = canvas.save()
    canvas.clipPath(path)
    super.dispatchDraw(canvas)
    canvas.restoreToCount(checkpoint)
  }
}
