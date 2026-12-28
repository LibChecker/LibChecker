package com.absinthe.libchecker.services

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.IBinder
import android.view.Display
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.SurfaceControlViewHost
import android.view.SurfaceControlViewHostHidden
import android.view.SurfacePackageHidden
import android.view.SurfaceView
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import androidx.annotation.RequiresApi
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.extensions.dp
import dev.rikka.tools.refine.Refine

@RequiresApi(Build.VERSION_CODES.R)
internal class BadgeTouch(private val context: Context, private val token: IBinder?) {
  private var host: SurfaceControlViewHost? = null
  private var surface: SurfaceControlViewHost.SurfacePackage? = null

  // The size-only overload makes the embedded window focusable and a tap can
  // bring its host activity to the foreground, cancelling the gesture.
  private fun touchParams(width: Int, height: Int) = WindowManager.LayoutParams(
    width,
    height,
    WindowManager.LayoutParams.TYPE_APPLICATION,
    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
    PixelFormat.TRANSPARENT
  )

  @Suppress("DEPRECATION")
  fun attach(width: Int, height: Int, toggle: (Float) -> Unit, press: (Boolean, Boolean) -> Unit, drag: (Float, Float, Float, Float, Boolean) -> Unit): SurfaceControl? {
    // On MagicOS, relayout can shrink the input region to 1x1 even when the
    // card is full size. Reuse the host only across equal-sized updates.
    val view = host?.view as SwipeView?
    if (view == null || view.width != width || view.height != height) {
      detach()
      val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
      val created = SurfaceControlViewHost(context, display, token)
      host = created
      Refine.unsafeCast<SurfaceControlViewHostHidden>(created)
        .setView(SwipeView(context, toggle, press, drag), touchParams(width, height))
    } else {
      view.rebind(toggle, press, drag)
    }
    val pkg = surface ?: host?.surfacePackage?.also { surface = it } ?: return null
    return if (OsUtils.atLeastU()) pkg.surfaceControl else Refine.unsafeCast<SurfacePackageHidden>(pkg).surfaceControl
  }

  fun detach() {
    surface?.release()
    surface = null
    host?.release()
    host = null
  }

  companion object {
    @Suppress("DEPRECATION")
    fun hostToken(root: ViewGroup): IBinder? {
      // SurfaceView exposes the input token of its attached window on API 30+.
      val view = SurfaceView(root.context)
      root.addView(view, 0, 0)
      return try {
        view.hostToken
      } finally {
        root.removeView(view)
      }
    }
  }
}

@SuppressLint("ClickableViewAccessibility")
internal class SwipeView(context: Context, private var toggle: (Float) -> Unit, private var press: (Boolean, Boolean) -> Unit, private var drag: (Float, Float, Float, Float, Boolean) -> Unit) : View(context) {
  private val slop = ViewConfiguration.get(context).scaledTouchSlop
  private val tracker = VelocityTracker.obtain()
  private var x = 0f
  private var y = 0f
  private var downY = 0f
  private var moving = false
  private var cancelled = false
  private var touching = false
  private var held = false
  private val confirmHold = Runnable {
    if (touching && !moving && !held) {
      held = true
      press(true, true)
      try {
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
      } catch (_: RuntimeException) {
        // System haptics are optional on a remote window.
      }
    }
  }

  private fun endTouch() {
    removeCallbacks(confirmHold)
    if (touching) {
      touching = false
      press(false, held)
    }
    held = false
  }

  fun rebind(onToggle: (Float) -> Unit, onPress: (Boolean, Boolean) -> Unit, next: (Float, Float, Float, Float, Boolean) -> Unit) {
    endTouch()
    press = onPress
    cancelled = true
    moving = false
    toggle = onToggle
    drag = next
  }

  private fun hitsButton(x: Float, y: Float) = kotlin.math.abs(x - (width - 32.dp)) <= 24.dp && y >= height - 48.dp && y <= height

  override fun onTouchEvent(event: MotionEvent): Boolean {
    if (cancelled && event.actionMasked != MotionEvent.ACTION_DOWN) return true
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        endTouch()
        cancelled = false
        tracker.clear()
        moving = false
        downY = event.y
        x = event.rawX
        y = event.rawY
        touching = true
        press(true, false)
        postDelayed(confirmHold, ViewConfiguration.getLongPressTimeout().toLong())
      }

      MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
        cancelled = true
        endTouch()
        if (moving) drag(0f, 0f, 0f, 0f, true)
        moving = false
        return true
      }
    }
    if (held) {
      if (event.actionMasked == MotionEvent.ACTION_UP) endTouch()
      return true
    }
    // The layer moves under the finger, so local velocity underestimates a flick.
    val offsetX = event.rawX - event.x
    val offsetY = event.rawY - event.y
    event.offsetLocation(offsetX, offsetY)
    tracker.addMovement(event)
    event.offsetLocation(-offsetX, -offsetY)
    val dx = event.rawX - x
    val dy = event.rawY - y
    when (event.actionMasked) {
      MotionEvent.ACTION_MOVE -> {
        if (dx * dx + dy * dy > slop * slop) moving = true
        if (moving) {
          removeCallbacks(confirmHold)
          drag(dx, dy, 0f, 0f, false)
        }
      }

      MotionEvent.ACTION_UP -> if (moving || dx * dx + dy * dy > slop * slop) {
        tracker.computeCurrentVelocity(1000)
        drag(dx, dy, tracker.xVelocity, tracker.yVelocity, true)
        moving = false
      } else if (hitsButton(event.x, event.y) && hitsButton(event.x - dx, downY)) {
        // The layer scales vertically during expansion. Let the overlay apply
        // the 48dp hit target in screen pixels using the current frame height.
        toggle((height - minOf(downY, event.y)) / height)
      }
    }
    if (event.actionMasked == MotionEvent.ACTION_UP) endTouch()
    return true
  }

  override fun onDetachedFromWindow() {
    endTouch()
    tracker.recycle()
    super.onDetachedFromWindow()
  }
}
