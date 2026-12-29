package com.absinthe.libchecker.view.app

import android.content.Context
import android.graphics.drawable.TransitionDrawable
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.content.ContextCompat
import androidx.core.view.marginTop
import com.absinthe.libchecker.R
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.absinthe.libchecker.view.AViewGroup

class BottomSheetHeaderView(context: Context) : AViewGroup(context) {

  private val handler = View(context).apply {
    layoutParams = LayoutParams(36.dp, 4.dp)
    background = TransitionDrawable(
      arrayOf(
        ContextCompat.getDrawable(context, R.drawable.bg_dialog_handler),
        ContextCompat.getDrawable(context, R.drawable.bg_dialog_handler_activated)
      )
    )
    addView(this)
  }

  val title =
    AppCompatTextView(ContextThemeWrapper(context, R.style.TextView_SansSerifMedium)).apply {
      layoutParams = LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      ).also {
        it.topMargin = 16.dp
      }
      setPadding(16.dp, 0, 16.dp, 0)
      setTextAppearance(context.getResourceIdByAttr(com.google.android.material.R.attr.textAppearanceHeadline5))
      gravity = Gravity.CENTER_HORIZONTAL
      addView(this)
    }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    handler.autoMeasure()
    title.autoMeasure()
    setMeasuredDimension(
      measuredWidth,
      handler.marginTop + handler.measuredHeight + title.marginTop + title.measuredHeight
    )
  }

  override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
    // Keep the odd pixel on the right in both layout directions.
    val left = handler.toHorizontalCenter(this)
    handler.layout(left, 0, left + handler.measuredWidth, handler.measuredHeight)
    title.layout(0, handler.bottom + title.marginTop)
  }

  fun onHandlerActivated(activated: Boolean) {
    if (activated) {
      (handler.background as TransitionDrawable).startTransition(150)
    } else {
      (handler.background as TransitionDrawable).reverseTransition(150)
    }
  }
}
