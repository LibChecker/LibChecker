package com.absinthe.libchecker.view.app

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.children
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.ui.adapter.addSpacingDecoration
import com.absinthe.libchecker.ui.app.BottomSheetRecyclerView
import com.absinthe.libchecker.utils.extensions.dp

open class BottomSheetScaffoldView(context: Context) :
  LinearLayout(context),
  IHeaderView {

  protected val header = BottomSheetHeaderView(context).apply {
    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
  }

  init {
    orientation = VERTICAL
    addView(header)
  }

  override fun getHeaderView(): BottomSheetHeaderView = header

  protected fun createMenuList(adapter: RecyclerView.Adapter<*>) = BottomSheetRecyclerView(context).apply {
    configureVerticalList()
    layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    this.adapter = adapter
  }

  protected fun createDetailList(adapter: RecyclerView.Adapter<*>) = BottomSheetRecyclerView(context).apply {
    configureVerticalList()
    layoutParams = FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    this.adapter = adapter
    addSpacingDecoration(4.dp)
  }

  /** Keep the list viewport full width and apply the sheet inset as content padding. */
  protected fun addFullWidthList(list: RecyclerView) {
    val start = paddingStart
    val end = paddingEnd
    setPaddingRelative(0, paddingTop, 0, paddingBottom)
    children.forEach { child ->
      child.updateLayoutParams<LayoutParams> {
        marginStart += start
        marginEnd += end
      }
    }
    list.setPaddingRelative(list.paddingStart + start, list.paddingTop, list.paddingEnd + end, list.paddingBottom)
    addView(list)
  }

  fun addContentView(content: View) {
    addView(content)
  }
}

internal fun View.applySheetPadding(padding: Int) {
  // Preserve the extra pixel from the previous unmeasured navigation bar offset (-1).
  setPadding(padding, padding, padding, padding + 1)
}
