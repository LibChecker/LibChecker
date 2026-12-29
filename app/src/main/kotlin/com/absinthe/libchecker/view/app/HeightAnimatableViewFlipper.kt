package com.absinthe.libchecker.view.app

import android.animation.ValueAnimator
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.widget.ViewFlipper
import androidx.core.animation.doOnEnd
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.interpolator.view.animation.FastOutSlowInInterpolator

internal class HeightAnimatableViewFlipper(context: Context) : ViewFlipper(context) {
  var animationDuration = 350L
  private val interpolator = FastOutSlowInInterpolator()
  private var heightAnimator: ValueAnimator? = null
  private var touchBottom: Int? = null

  fun show(view: View) {
    if (currentView === view) return
    val running = heightAnimator
    if (running != null && running.isRunning) {
      running.doOnEnd { show(view) }
      return
    }
    val previous = currentView ?: return
    displayedChild = indexOfChild(view)
    view.alpha = 0f
    view.animate().alpha(1f).setDuration(animationDuration).setInterpolator(interpolator)
      .withStartAction { view.isVisible = true }.start()
    previous.alpha = 1f
    previous.animate().alpha(0f).setDuration(animationDuration).setInterpolator(interpolator)
      .withStartAction { previous.isVisible = true }
      .withEndAction { previous.isVisible = false }.start()

    doOnLayout {
      val padding = paddingTop + paddingBottom
      heightAnimator?.cancel()
      heightAnimator = ValueAnimator.ofInt(previous.height + padding, view.height + padding).apply {
        duration = animationDuration
        interpolator = this@HeightAnimatableViewFlipper.interpolator
        addUpdateListener { touchBottom = top + (it.animatedValue as Int) }
        start()
      }
    }
  }

  override fun generateDefaultLayoutParams() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

  override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
    touchBottom?.let { bottom ->
      if (ev.x.toInt() !in 0 until width || ev.y.toInt() !in 0 until bottom) return false
    }
    return super.dispatchTouchEvent(ev)
  }

  override fun onDetachedFromWindow() {
    heightAnimator?.cancel()
    super.onDetachedFromWindow()
  }
}
