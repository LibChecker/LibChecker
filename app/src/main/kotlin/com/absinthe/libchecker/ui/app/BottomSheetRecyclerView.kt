package com.absinthe.libchecker.ui.app

import android.content.Context
import android.util.AttributeSet
import androidx.recyclerview.widget.LinearLayoutManager
import rikka.widget.borderview.BorderRecyclerView

open class BottomSheetRecyclerView : BorderRecyclerView {

  constructor(context: Context) : super(context)
  constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
  constructor(context: Context, attrs: AttributeSet?, defStyle: Int) : super(
    context,
    attrs,
    defStyle
  )

  init {
    // BottomSheetBehavior discovers and coordinates its scrolling child through nested scrolling.
    isNestedScrollingEnabled = true
  }

  fun configureVerticalList() {
    overScrollMode = OVER_SCROLL_NEVER
    layoutManager = LinearLayoutManager(context)
    isVerticalScrollBarEnabled = false
    clipToPadding = false
    clipChildren = false
  }
}
