package com.absinthe.libchecker.ui.home

import android.graphics.Point
import android.graphics.PointF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.children
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.R
import kotlin.math.abs

/** Observe the gesture without taking ordinary taps or vertical/horizontal scrolling. */
fun installRecentVisitDrag(list: RecyclerView, onHold: (View, Int, PointF?) -> Boolean) {
  val slop = ViewConfiguration.get(list.context).scaledTouchSlop
  var touched: View? = null
  val down = PointF()
  val touch = PointF()
  val hold = Runnable {
    val row = touched
    touched = null
    if (row != null && row.isAttachedToWindow && list.scrollState == RecyclerView.SCROLL_STATE_IDLE) {
      val position = list.getChildAdapterPosition(row)
      if (position != RecyclerView.NO_POSITION) onHold(row, position, PointF(touch.x, touch.y))
    }
  }
  fun cancel() {
    list.removeCallbacks(hold)
    touched = null
  }
  list.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
    override fun onInterceptTouchEvent(rv: RecyclerView, event: MotionEvent): Boolean {
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          cancel()
          touched = rv.findChildViewUnder(event.x, event.y)
          down.set(event.x, event.y)
          touched?.let {
            touch.set(event.x - it.x, event.y - it.y)
            list.postDelayed(hold, maxOf(750L, ViewConfiguration.getLongPressTimeout().toLong() + 200L))
          }
        }

        MotionEvent.ACTION_MOVE -> if (abs(event.x - down.x) > slop || abs(event.y - down.y) > slop) cancel()

        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> cancel()
      }
      return false
    }

    override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
      if (disallowIntercept) cancel()
    }
  })
  fun bindAccessibility(row: View) {
    ViewCompat.replaceAccessibilityAction(
      row,
      AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
      list.context.getString(R.string.shortcuts_pin)
    ) { _, _ ->
      val position = list.getChildAdapterPosition(row)
      position != RecyclerView.NO_POSITION && onHold(row, position, null)
    }
  }
  list.children.forEach(::bindAccessibility)
  list.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
    override fun onChildViewAttachedToWindow(view: View) = bindAccessibility(view)
    override fun onChildViewDetachedFromWindow(view: View) {
      if (view === touched) cancel()
    }
  })
  list.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
    override fun onViewAttachedToWindow(view: View) = Unit
    override fun onViewDetachedFromWindow(view: View) = cancel()
  })
}
