package com.absinthe.libchecker.view

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.appcompat.widget.AppCompatImageView
import androidx.appcompat.widget.AppCompatTextView
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import coil3.load
import com.absinthe.libchecker.R
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.google.android.material.R as MaterialR
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

class CollapsedToolbarView @JvmOverloads constructor(
  context: Context,
  attrs: AttributeSet? = null
) : AViewGroup(context, attrs) {

  private val iconView = AppCompatImageView(context).apply {
    layoutParams = LayoutParams(ICON_SIZE, ICON_SIZE)
    scaleType = ImageView.ScaleType.CENTER_INSIDE
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    setImageResource(R.drawable.ic_icon_blueprint)
    addView(this)
  }

  private val titleView = AppCompatTextView(context).apply {
    layoutParams = LayoutParams(
      ViewGroup.LayoutParams.WRAP_CONTENT,
      ViewGroup.LayoutParams.WRAP_CONTENT
    )
    setSingleLine()
    ellipsize = TextUtils.TruncateAt.END
    includeFontPadding = false
    setTextAppearance(context.getResourceIdByAttr(MaterialR.attr.textAppearanceTitleMedium))
    setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurface))
    setTypeface(typeface, Typeface.BOLD)
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    addView(this)
  }

  private val contentGap get() = if (hasOnClickListeners()) 6.dp else 10.dp
  private val visibilityInterpolator = FastOutSlowInInterpolator()
  private var revealAnimator: ValueAnimator? = null
  private var revealProgress = 0f
  private var revealRequested = false
  private var blurBucket = Int.MIN_VALUE

  init {
    clipChildren = false
    clipToPadding = false
    setPadding(BLUR_OUTSET, BLUR_OUTSET, BLUR_OUTSET, BLUR_OUTSET)
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    updateStartTranslation()
    applyRevealProgress(0f)
  }

  fun bindTitle(appName: CharSequence) {
    titleView.text = appName
    contentDescription = appName
    requestLayout()
  }

  fun setIcon(icon: Any?) {
    if (icon == null) {
      setFallbackIcon()
    } else {
      iconView.load(icon)
    }
  }

  fun setFallbackIcon() {
    iconView.setImageResource(R.drawable.ic_icon_blueprint)
  }

  fun setTitleClickListener(listener: OnClickListener) {
    setOnClickListener(listener)
    // The interactive pill needs less horizontal space than the passive blur animation.
    setPaddingRelative(8.dp, BLUR_OUTSET, 12.dp, BLUR_OUTSET)
    updateStartTranslation()
    isClickable = revealProgress > 0f
  }

  fun resetCollapse() {
    revealAnimator?.cancel()
    revealAnimator = null
    revealRequested = false
    applyRevealProgress(0f)
  }

  fun updateCollapseFraction(collapseFraction: Float) {
    val shouldReveal = resolveCollapsedToolbarVisibility(
      collapseFraction = collapseFraction,
      currentlyRevealed = revealRequested
    )
    if (shouldReveal == revealRequested) return

    revealRequested = shouldReveal
    animateRevealProgress(if (shouldReveal) 1f else 0f)
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val availableWidth = when (MeasureSpec.getMode(widthMeasureSpec)) {
      MeasureSpec.UNSPECIFIED -> Int.MAX_VALUE
      else -> MeasureSpec.getSize(widthMeasureSpec)
    }
    val availableHeight = when (MeasureSpec.getMode(heightMeasureSpec)) {
      MeasureSpec.UNSPECIFIED -> Int.MAX_VALUE
      else -> MeasureSpec.getSize(heightMeasureSpec)
    }

    iconView.measure(ICON_SIZE.toExactlyMeasureSpec(), ICON_SIZE.toExactlyMeasureSpec())
    val titleMaxWidth = (availableWidth - paddingStart - paddingEnd - ICON_SIZE - contentGap)
      .coerceAtLeast(0)
    titleView.measure(
      titleMaxWidth.toAtMostMeasureSpec(),
      (availableHeight - paddingTop - paddingBottom).coerceAtLeast(0).toAtMostMeasureSpec()
    )

    val contentWidth = iconView.measuredWidth + contentGap + titleView.measuredWidth
    val contentHeight = maxOf(iconView.measuredHeight, titleView.measuredHeight)
    setMeasuredDimension(
      resolveSize(paddingStart + contentWidth + paddingEnd, widthMeasureSpec),
      resolveSize(paddingTop + contentHeight + paddingBottom, heightMeasureSpec)
    )
  }

  override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
    val centerY = paddingTop + (height - paddingTop - paddingBottom) / 2
    val iconTop = centerY - iconView.measuredHeight / 2
    val titleTop = centerY - titleView.measuredHeight / 2

    if (layoutDirection == View.LAYOUT_DIRECTION_RTL) {
      var nextRight = width - paddingStart
      iconView.layout(nextRight - iconView.measuredWidth, iconTop, nextRight, iconTop + iconView.measuredHeight)
      nextRight -= iconView.measuredWidth + contentGap
      titleView.layout(
        nextRight - titleView.measuredWidth,
        titleTop,
        nextRight,
        titleTop + titleView.measuredHeight
      )
    } else {
      var nextLeft = paddingStart
      iconView.layout(nextLeft, iconTop, nextLeft + iconView.measuredWidth, iconTop + iconView.measuredHeight)
      nextLeft += iconView.measuredWidth + contentGap
      titleView.layout(
        nextLeft,
        titleTop,
        nextLeft + titleView.measuredWidth,
        titleTop + titleView.measuredHeight
      )
    }
  }

  override fun onDetachedFromWindow() {
    revealAnimator?.cancel()
    revealAnimator = null
    clearBlur()
    super.onDetachedFromWindow()
  }

  override fun onRtlPropertiesChanged(layoutDirection: Int) {
    super.onRtlPropertiesChanged(layoutDirection)
    updateStartTranslation()
  }

  private fun animateRevealProgress(targetProgress: Float) {
    revealAnimator?.cancel()
    val remainingDistance = abs(targetProgress - revealProgress)
    if (remainingDistance == 0f) return

    revealAnimator = ValueAnimator.ofFloat(revealProgress, targetProgress).apply {
      duration = (REVEAL_DURATION_MILLIS * remainingDistance).roundToLong().coerceAtLeast(1L)
      interpolator = visibilityInterpolator
      addUpdateListener {
        applyRevealProgress(it.animatedValue as Float)
      }
      start()
    }
  }

  private fun applyRevealProgress(progress: Float) {
    revealProgress = progress.coerceIn(0f, 1f)
    val motion = calculateCollapsedToolbarMotion(revealProgress)
    visibility = if (revealProgress > 0f) VISIBLE else INVISIBLE
    isClickable = hasOnClickListeners() && revealProgress > 0f
    alpha = motion.alpha
    translationY = ENTRY_TRANSLATION * motion.translationFraction
    applyBlur(MAX_BLUR_RADIUS * motion.blurFraction)
  }

  private fun applyBlur(radius: Float) {
    if (!OsUtils.atLeastS()) return

    val bucket = radius.coerceAtLeast(0f).roundToInt()
    if (bucket == blurBucket) return
    blurBucket = bucket
    setRenderEffect(
      if (bucket == 0) {
        null
      } else {
        RenderEffect.createBlurEffect(
          bucket.toFloat(),
          bucket.toFloat(),
          Shader.TileMode.CLAMP
        )
      }
    )
  }

  private fun clearBlur() {
    if (!OsUtils.atLeastS()) return
    blurBucket = 0
    setRenderEffect(null)
  }

  private fun updateStartTranslation() {
    // Interactive titles must stay inside the space Toolbar reserves after its navigation button.
    translationX = if (hasOnClickListeners()) {
      0f
    } else if (layoutDirection == View.LAYOUT_DIRECTION_RTL) {
      START_ALIGNMENT_OFFSET
    } else {
      -START_ALIGNMENT_OFFSET
    }
  }

  private companion object {
    val ICON_SIZE = 28.dp
    val ENTRY_TRANSLATION = 6.dp.toFloat()
    val MAX_BLUR_RADIUS = 18.dp.toFloat()
    val BLUR_OUTSET = 18.dp
    val START_ALIGNMENT_OFFSET = 24.dp.toFloat()
    const val REVEAL_DURATION_MILLIS = 360L
  }
}

internal data class CollapsedToolbarMotion(
  val alpha: Float,
  val translationFraction: Float,
  val blurFraction: Float
)

internal fun calculateCollapsedToolbarMotion(progress: Float): CollapsedToolbarMotion {
  val clampedProgress = progress.coerceIn(0f, 1f)
  val hiddenFraction = 1f - clampedProgress
  val blurFraction = sqrt(hiddenFraction)
  return CollapsedToolbarMotion(
    alpha = (clampedProgress * 1.5f).coerceAtMost(1f),
    translationFraction = blurFraction,
    blurFraction = blurFraction
  )
}

internal fun resolveCollapsedToolbarVisibility(
  collapseFraction: Float,
  currentlyRevealed: Boolean
): Boolean {
  return when {
    collapseFraction >= COLLAPSED_TOOLBAR_REVEAL_THRESHOLD -> true
    collapseFraction <= COLLAPSED_TOOLBAR_HIDE_THRESHOLD -> false
    else -> currentlyRevealed
  }
}

private const val COLLAPSED_TOOLBAR_REVEAL_THRESHOLD = 0.68f
private const val COLLAPSED_TOOLBAR_HIDE_THRESHOLD = 0.52f
