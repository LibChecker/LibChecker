package com.absinthe.libchecker.services

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.IBinder
import android.view.Display
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.SurfaceControlViewHost
import android.view.SurfacePackageHidden
import android.view.SurfaceView
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.annotation.RequiresApi
import com.absinthe.libchecker.utils.OsUtils
import dev.rikka.tools.refine.Refine

@RequiresApi(Build.VERSION_CODES.R)
internal class BadgeTouch(private val context: Context, private val token: IBinder?) {
  private var host: SurfaceControlViewHost? = null
  private var surface: SurfaceControlViewHost.SurfacePackage? = null

  @Suppress("DEPRECATION")
  fun attach(width: Int, height: Int, drag: (Float, Float, Float, Float, Boolean) -> Unit): SurfaceControl? {
    val window = host
    if (window == null) {
      val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
      val created = SurfaceControlViewHost(context, display, token)
      host = created
      created.setView(SwipeView(context, drag), width, height)
    } else {
      // The input host belongs to the visible card, not to each rule in a burst.
      val view = window.view as SwipeView
      view.rebind(drag)
      if (view.width != width || view.height != height) window.relayout(width, height)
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
private class SwipeView(context: Context, private var drag: (Float, Float, Float, Float, Boolean) -> Unit) : View(context) {
  private val slop = ViewConfiguration.get(context).scaledTouchSlop
  private val tracker = VelocityTracker.obtain()
  private var x = 0f
  private var y = 0f
  private var moving = false
  private var cancelled = false

  fun rebind(next: (Float, Float, Float, Float, Boolean) -> Unit) {
    cancelled = true
    moving = false
    drag = next
  }

  override fun onTouchEvent(event: MotionEvent): Boolean {
    if (cancelled && event.actionMasked != MotionEvent.ACTION_DOWN) return true
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        cancelled = false
        tracker.clear()
        moving = false
        x = event.rawX
        y = event.rawY
      }

      MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
        cancelled = true
        if (moving) drag(0f, 0f, 0f, 0f, true)
        moving = false
        return true
      }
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
        if (moving) drag(dx, dy, 0f, 0f, false)
      }

      MotionEvent.ACTION_UP -> if (moving || dx * dx + dy * dy > slop * slop) {
        tracker.computeCurrentVelocity(1000)
        drag(dx, dy, tracker.xVelocity, tracker.yVelocity, true)
        moving = false
      }
    }
    return true
  }

  override fun onDetachedFromWindow() {
    tracker.recycle()
    super.onDetachedFromWindow()
  }
}
