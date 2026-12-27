package com.absinthe.libchecker.view.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.PopupWindow
import kotlin.math.roundToInt

abstract class BalloonPopupWindow internal constructor(
  context: Context,
  private val openDurationMs: Long,
  private val closeDurationMs: Long
) : PopupWindow(context) {
  protected val overlay = FrameLayout(context)
  protected abstract val progress: Float
  protected var closing = false
    private set
  private var animator: ValueAnimator? = null

  init {
    contentView = overlay
    width = ViewGroup.LayoutParams.MATCH_PARENT
    height = ViewGroup.LayoutParams.MATCH_PARENT
    isFocusable = true
    // The host is edge-to-edge; default popup clipping cuts the blur off at system bars.
    isClippingEnabled = false
    inputMethodMode = INPUT_METHOD_NOT_NEEDED
    animationStyle = 0
    setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    overlay.setOnClickListener { dismiss() }
    overlay.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
      if (oldRight > oldLeft && oldBottom > oldTop &&
        (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop)
      ) {
        dismissImmediately()
      }
    }
  }

  protected abstract fun applyProgress(value: Float)

  protected fun animateOpen() = animateTo(1f, openDurationMs)

  override fun dismiss() = close()

  fun close(after: (() -> Unit)? = null) {
    if (!isShowing || closing) return
    closing = true
    animateTo(0f, closeDurationMs) {
      dismissImmediately()
      after?.invoke()
    }
  }

  fun dismissImmediately() {
    clearEffects()
    super.dismiss()
  }

  protected open fun clearEffects() = cancelAnimation()

  private fun cancelAnimation() {
    animator?.removeAllListeners()
    animator?.cancel()
    animator = null
  }

  private fun animateTo(target: Float, durationMs: Long, after: (() -> Unit)? = null) {
    cancelAnimation()
    val next = ValueAnimator.ofFloat(progress, target).apply {
      duration = (durationMs * kotlin.math.abs(target - progress)).roundToInt().toLong().coerceAtLeast(1L)
      interpolator = PathInterpolator(.2f, 0f, 0f, 1f)
      addUpdateListener { applyProgress(it.animatedValue as Float) }
      addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: Animator) {
          after?.invoke()
        }
      })
    }
    animator = next
    next.start()
  }
}
