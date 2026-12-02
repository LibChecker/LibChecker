package com.absinthe.libchecker.view.app

import android.content.Context
import android.util.AttributeSet
import android.view.ViewGroup

/** Lays out children in reading order, starting a new row when the next child and its margins do not fit. */
open class WrappingRowLayout @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : ViewGroup(context, attrs) {
  private data class Row(val first: Int, val end: Int, val height: Int)

  private val rows = mutableListOf<Row>()
  var centerChildrenVertically = false
    set(value) {
      field = value
      requestLayout()
    }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val horizontalPadding = paddingLeft + paddingRight
    val widthLimit = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
      Int.MAX_VALUE
    } else {
      (MeasureSpec.getSize(widthMeasureSpec) - horizontalPadding).coerceAtLeast(0)
    }
    rows.clear()
    var first = -1
    var rowWidth = 0
    var rowHeight = 0
    var widestRow = 0
    var height = paddingTop + paddingBottom
    var childState = 0
    for (index in 0 until childCount) {
      val child = getChildAt(index)
      if (child.visibility == GONE) continue
      val params = child.layoutParams as MarginLayoutParams
      params.resolveLayoutDirection(layoutDirection)
      val horizontalSpace = horizontalPadding + params.leftMargin + params.rightMargin
      val availableWidth = (widthLimit - params.leftMargin - params.rightMargin).coerceAtLeast(0)
      child.measure(
        getChildMeasureSpec(widthMeasureSpec, horizontalSpace, minOf(params.width, availableWidth)),
        getChildMeasureSpec(heightMeasureSpec, paddingTop + paddingBottom + params.topMargin + params.bottomMargin, params.height)
      )
      val childWidth = child.measuredWidth + params.leftMargin + params.rightMargin
      if (first >= 0 && childWidth > widthLimit - rowWidth) {
        rows.add(Row(first, index, rowHeight))
        widestRow = maxOf(widestRow, rowWidth)
        height += rowHeight
        first = -1
        rowWidth = 0
        rowHeight = 0
      }
      if (first < 0) first = index
      rowWidth += childWidth
      rowHeight = maxOf(rowHeight, child.measuredHeight + params.topMargin + params.bottomMargin)
      childState = combineMeasuredStates(childState, child.measuredState)
    }
    if (first >= 0) rows.add(Row(first, childCount, rowHeight))
    val width = maxOf(widestRow, rowWidth) + horizontalPadding
    setMeasuredDimension(
      resolveSizeAndState(maxOf(suggestedMinimumWidth, width), widthMeasureSpec, childState),
      resolveSizeAndState(maxOf(suggestedMinimumHeight, height + rowHeight), heightMeasureSpec, childState shl MEASURED_HEIGHT_STATE_SHIFT)
    )
  }

  override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
    val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
    var rowTop = paddingTop
    for (row in rows) {
      var start = paddingStart
      for (index in row.first until row.end) {
        val child = getChildAt(index)
        if (child.visibility == GONE) continue
        val params = child.layoutParams as MarginLayoutParams
        start += if (rtl) params.rightMargin else params.leftMargin
        val left = if (rtl) width - start - child.measuredWidth else start
        val extraHeight = row.height - params.topMargin - params.bottomMargin - child.measuredHeight
        val top = rowTop + params.topMargin + if (centerChildrenVertically) extraHeight / 2 else 0
        child.layout(left, top, left + child.measuredWidth, top + child.measuredHeight)
        start += child.measuredWidth + if (rtl) params.leftMargin else params.rightMargin
      }
      rowTop += row.height
    }
  }

  override fun generateDefaultLayoutParams() = MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)

  override fun generateLayoutParams(attrs: AttributeSet) = MarginLayoutParams(context, attrs)

  override fun generateLayoutParams(params: LayoutParams) = MarginLayoutParams(params)

  override fun checkLayoutParams(params: LayoutParams) = params is MarginLayoutParams
}
