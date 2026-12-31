package com.absinthe.libchecker.domain.app.detail.ui.view

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.annotation.ColorInt
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.view.drawable.setG2Shape
import com.google.android.material.R as MaterialR
import com.google.android.material.chip.Chip

// Keep one adapter position per library or component for deep links, selection and scroll restoration.
internal class GroupedLibraryView(context: Context, val row: View, @ColorInt headerColor: Int) : LinearLayout(context) {
  private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeWidth = 1.dp.toFloat()
    color = context.getColorByAttr(MaterialR.attr.colorOutlineVariant)
  }
  private val label = Chip(context).apply {
    ellipsize = TextUtils.TruncateAt.MIDDLE
    isCheckable = false
  }
  private val header = LinearLayout(context).apply {
    gravity = Gravity.CENTER_VERTICAL or Gravity.END
    setPadding(12.dp, 0, 8.dp, 0)
    minimumHeight = 48.dp
    setBackgroundColor(headerColor)
    addView(label)
    ViewCompat.setAccessibilityHeading(label, true)
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    isClickable = true
  }
  private val question = AppCompatImageView(context).apply {
    setImageResource(R.drawable.ic_question)
    scaleType = ImageView.ScaleType.CENTER
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
  }
  private val frame = Path()
  private var last = false

  init {
    row.isClickable = false
    row.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    orientation = VERTICAL
    addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    addView(
      LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(row, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(question, LayoutParams(48.dp, 48.dp))
      },
      LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    )
  }

  fun bind(item: LibStringItemChip, colorful: Boolean, showLabels: Boolean, onSdkClick: () -> Unit) {
    val group = requireNotNull(item.group)
    val rule = group.rule
    val unknown = rule == null
    val inferred = item.suggestion != null
    last = group.index == group.count - 1
    header.isVisible = group.index == 0 && (unknown || showLabels)
    setPadding(10.dp, if (group.index == 0) 8.dp else 0, 10.dp, if (last) 4.dp else 0)
    question.isVisible = !unknown && inferred
    if (header.isVisible) {
      if (rule == null) {
        label.setText(R.string.detail_sdk_possible)
        label.setChipIconResource(R.drawable.ic_question)
      } else {
        label.text = group.label
        label.chipIcon = RuleChipIconCache.newDrawable(context, rule, colorful)
      }
      label.setOnClickListener(if (unknown) null else OnClickListener { onSdkClick() })
      label.isClickable = !unknown
      label.isFocusable = !unknown
    }
    contentDescription = listOfNotNull(
      row.contentDescription,
      when {
        inferred -> context.getString(R.string.detail_sdk_possible)
        showLabels -> group.label
        else -> null
      }
    ).joinToString(", ")
    invalidate()
  }

  override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
    super.onLayout(changed, left, top, right, bottom)
    val radius = 14.dp.toFloat()
    val inset = outline.strokeWidth / 2
    // Extend open ends past the G2 curve so adjacent rows meet on a straight edge.
    frame.setG2Shape(
      paddingLeft.toFloat(),
      if (paddingTop > 0) paddingTop + inset else -radius * 2,
      width - paddingRight.toFloat(),
      if (last) height - paddingBottom - inset else height + radius * 2,
      radius
    )
  }

  override fun dispatchDraw(canvas: Canvas) {
    val save = canvas.save()
    canvas.clipPath(frame)
    super.dispatchDraw(canvas)
    canvas.restoreToCount(save)
    canvas.drawPath(frame, outline)
    if (!last) {
      val y = height - outline.strokeWidth / 2
      canvas.drawLine(paddingLeft + 12.dp.toFloat(), y, width - paddingRight - 12.dp.toFloat(), y, outline)
    }
  }
}
