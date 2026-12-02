package com.absinthe.libchecker.view.app

import android.animation.ValueAnimator
import android.view.View
import android.view.animation.PathInterpolator
import com.absinthe.libchecker.R
import com.absinthe.libchecker.utils.extensions.lerp
import com.google.android.material.shape.Shapeable

internal class SegmentedRowPressShape(private val view: View, private val shape: Shapeable) {
  private val outerRadius = view.resources.getDimension(R.dimen.settings_preference_corner_radius)
  private val innerRadius = view.resources.getDimension(R.dimen.settings_preference_inner_corner_radius)
  private val baseShape = shape.shapeAppearanceModel
  private var outerTop: Boolean? = null
  private var outerBottom = false
  private var pressed = false
  private var progress = 0f
  private var animator: ValueAnimator? = null

  fun bind(outerTop: Boolean, outerBottom: Boolean, pressed: Boolean, reset: Boolean) {
    if (reset || this.outerTop != outerTop || this.outerBottom != outerBottom || this.pressed != pressed) {
      this.outerTop = outerTop
      this.outerBottom = outerBottom
      this.pressed = pressed
      finish()
    }
  }

  fun setPressed(pressed: Boolean) {
    if (outerTop == null || this.pressed == pressed) return
    this.pressed = pressed
    val target = if (pressed) 1f else 0f
    if (progress == target || (outerTop == true && outerBottom) || !view.isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) {
      finish()
      return
    }
    animator?.cancel()
    animator = ValueAnimator.ofFloat(progress, target).apply {
      duration = if (pressed) 120L else 220L
      interpolator = EXPRESSIVE_INTERPOLATOR
      addUpdateListener { applyProgress(it.animatedValue as Float) }
      start()
    }
  }

  fun finish() {
    animator?.cancel()
    animator = null
    if (outerTop != null) applyProgress(if (pressed) 1f else 0f)
  }

  private fun applyProgress(value: Float) {
    progress = value
    val radius = lerp(innerRadius, outerRadius, progress)
    val top = if (outerTop == true) outerRadius else radius
    val bottom = if (outerBottom) outerRadius else radius
    shape.shapeAppearanceModel = baseShape.toBuilder()
      .setTopLeftCornerSize(top)
      .setTopRightCornerSize(top)
      .setBottomLeftCornerSize(bottom)
      .setBottomRightCornerSize(bottom)
      .build()
  }

  companion object {
    val EXPRESSIVE_INTERPOLATOR = PathInterpolator(0.2f, 0f, 0f, 1f)
  }
}
