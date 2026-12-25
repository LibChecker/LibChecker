package com.absinthe.libchecker.domain.snapshot.list.ui.view

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout
import com.absinthe.libchecker.R
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.styledTextView
import com.absinthe.libchecker.utils.extensions.wrapContentParams

class SystemPropItemView @JvmOverloads constructor(
  context: Context,
  attrs: AttributeSet? = null,
  defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr) {

  val tvTitle =
    context.styledTextView(R.style.TextView_SansSerif).apply {
      layoutParams = wrapContentParams(::LayoutParams)
    }

  val tvText =
    context.styledTextView(R.style.TextView_SansSerifBlack).apply {
      layoutParams = wrapContentParams(::LayoutParams)
      setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurface))
    }

  init {
    orientation = VERTICAL
    setPadding(0, 3.dp, 0, 3.dp)
    addView(tvTitle)
    addView(tvText)
  }
}
