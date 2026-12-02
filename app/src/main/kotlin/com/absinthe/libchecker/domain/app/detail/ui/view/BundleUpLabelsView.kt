package com.absinthe.libchecker.domain.app.detail.ui.view

import android.animation.ValueAnimator
import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.absinthe.libchecker.R
import kotlin.math.roundToInt

/** Keeps the app name centered alone or above the file name as the app bar collapses. */
class BundleUpLabelsView(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
  private lateinit var owner: TextView
  private lateinit var split: TextView
  private val easing = FastOutSlowInInterpolator()
  private var collapseFraction = 0f
  private var labelProgress = 0f
  internal var onSplitVisibilityChanged: ((Boolean) -> Unit)? = null
    set(value) {
      field = value
      value?.invoke(labelProgress >= 0.5f)
    }
  private var targetWidthProgress = 0f
  private val widthProgress = FloatValueHolder(0f)
  private val widthSpring = SpringAnimation(widthProgress).apply {
    spring = SpringForce().apply {
      // A response of about 440 ms with critical damping keeps a quick flick from snapping the pill open.
      stiffness = 200f
      dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
    }
    setMinimumVisibleChange(0.001f)
    addUpdateListener { _, _, _ -> updateWidth() }
  }

  override fun onFinishInflate() {
    super.onFinishInflate()
    owner = findViewById(R.id.bundle_up_label)
    split = findViewById(R.id.bundle_up_split_label)
  }

  fun setCollapseFraction(fraction: Float) {
    val next = fraction.coerceIn(0f, 1f)
    if (collapseFraction == next) return
    collapseFraction = next
    val wasVisible = labelProgress >= 0.5f
    labelProgress = easing.getInterpolation(next)
    val visible = labelProgress >= 0.5f
    if (wasVisible != visible) onSplitVisibilityChanged?.invoke(visible)
    positionLabels()
    // Ease the width target evenly across the drag. Retargeting a running spring preserves velocity on reversal.
    targetWidthProgress = next * next * (3f - 2f * next)
    if (isAttachedToWindow && isLaidOut && split.measuredWidth > owner.measuredWidth && ValueAnimator.areAnimatorsEnabled()) {
      widthSpring.animateToFinalPosition(targetWidthProgress)
    } else {
      snapWidthToTarget()
    }
  }

  private fun snapWidthToTarget() {
    widthSpring.cancel()
    widthSpring.setStartVelocity(0f)
    widthProgress.value = targetWidthProgress
    updateWidth()
  }

  private fun updateWidth() {
    if (labelWidth() != measuredWidth) requestLayout()
  }

  override fun onDetachedFromWindow() {
    snapWidthToTarget()
    super.onDetachedFromWindow()
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    setMeasuredDimension(
      resolveSize(labelWidth(), widthMeasureSpec),
      resolveSize(owner.measuredHeight + split.measuredHeight, heightMeasureSpec)
    )
  }

  private fun labelWidth(): Int {
    val extra = (split.measuredWidth - owner.measuredWidth).coerceAtLeast(0)
    return owner.measuredWidth + (extra * widthProgress.value.coerceIn(0f, 1f)).roundToInt()
  }

  override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
    super.onLayout(changed, left, top, right, bottom)
    positionLabels()
  }

  private fun positionLabels() {
    // Both children start at the center. At full collapse their adjacent line boxes meet.
    owner.translationY = -split.height * 0.5f * labelProgress
    split.translationY = owner.height * 0.5f + split.height * 0.5f * (1f - labelProgress)
    split.alpha = labelProgress
    split.visibility = if (labelProgress == 0f) INVISIBLE else VISIBLE
  }
}
