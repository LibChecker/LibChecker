package com.absinthe.libchecker.domain.app.detail.ui.view

import android.content.Context
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.annotation.StringRes
import com.absinthe.libchecker.R
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.fullWidthParams
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getColorStateListByAttr
import com.absinthe.libchecker.utils.extensions.setSmoothRoundCorner
import com.absinthe.libchecker.utils.extensions.styledTextView
import com.absinthe.libchecker.utils.extensions.wrapContentParams
import com.google.android.material.card.MaterialCardView

open class AppInstallDetailSectionView(
  context: Context,
  @StringRes title: Int,
  protected val container: FrameLayout = MaterialCardView(context).apply {
    setSmoothRoundCorner(12.dp)
    strokeWidth = 1.dp
    strokeColor = context.getColorByAttr(com.google.android.material.R.attr.colorOutlineVariant)
    setCardBackgroundColor(context.getColorStateListByAttr(com.google.android.material.R.attr.colorSurfaceContainerHigh))
  }
) : LinearLayout(context) {

  private val titleView = context.styledTextView(R.style.TextView_SansSerifMedium).apply {
    layoutParams = wrapContentParams(::LayoutParams).also {
      it.topMargin = 8.dp
    }
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    setText(title)
  }

  init {
    container.layoutParams = fullWidthParams(::LayoutParams).also {
      it.topMargin = 8.dp
    }
    orientation = VERTICAL
    addView(titleView)
    addView(container)
  }

  protected fun setContentView(content: View) {
    content.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    content.isClickable = false
    content.isLongClickable = false
    content.isFocusable = false
    content.isFocusableInTouchMode = false
    container.addView(content)
  }
}
