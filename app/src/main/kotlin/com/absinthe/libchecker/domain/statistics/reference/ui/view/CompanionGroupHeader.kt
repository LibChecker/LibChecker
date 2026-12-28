package com.absinthe.libchecker.domain.statistics.reference.ui.view

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.annotation.StringRes
import androidx.appcompat.widget.AppCompatImageView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.view.ViewCompat
import androidx.core.view.isInvisible
import com.absinthe.libchecker.R
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.absinthe.libchecker.view.app.WrappingRowLayout
import com.absinthe.libchecker.view.drawable.G2PillDrawable
import com.google.android.material.R as MaterialR
import java.text.NumberFormat

internal class CompanionGroupHeader(context: Context) : LinearLayout(context) {
  private val arrow = AppCompatImageView(context).apply {
    setImageResource(R.drawable.ic_snapshot_expand_centered)
    imageTintList = ColorStateList.valueOf(context.getColorByAttr(MaterialR.attr.colorOnSurfaceVariant))
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
  }
  private val title = AppCompatTextView(context).apply {
    setTextAppearance(context.getResourceIdByAttr(MaterialR.attr.textAppearanceTitleMedium))
    setTypeface(typeface, Typeface.BOLD)
  }
  private val count = AppCompatTextView(context).apply {
    setTextAppearance(context.getResourceIdByAttr(MaterialR.attr.textAppearanceLabelMedium))
    setPaddingRelative(8.dp, 2.dp, 8.dp, 2.dp)
    gravity = Gravity.CENTER
    minimumWidth = 24.dp
    fontFeatureSettings = "tnum"
  }
  private var expanded = false

  init {
    layoutParams = ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    gravity = Gravity.CENTER_VERTICAL
    minimumHeight = 52.dp
    setPaddingRelative(20.dp, 10.dp, 20.dp, 10.dp)
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    ViewCompat.setAccessibilityHeading(this, true)
    addView(arrow, LayoutParams(12.dp, 12.dp).apply { marginEnd = 10.dp })
    addView(
      WrappingRowLayout(context).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        centerChildrenVertically = true
        addView(title, MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = 8.dp })
        addView(count)
      },
      LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
    )
  }

  fun bind(@StringRes label: Int, size: Int, isExpanded: Boolean, toggle: (Boolean) -> Unit) {
    val empty = size == 0
    title.setText(label)
    title.setTextColor(context.getColorByAttr(if (empty) MaterialR.attr.colorOnSurfaceVariant else MaterialR.attr.colorOnSurface))
    count.text = NumberFormat.getIntegerInstance(resources.configuration.locales[0]).format(size)
    count.setTextColor(context.getColorByAttr(if (empty) MaterialR.attr.colorOnSurfaceVariant else MaterialR.attr.colorOnSecondaryContainer))
    count.background = G2PillDrawable(context.getColorByAttr(if (empty) MaterialR.attr.colorSurfaceContainerHigh else MaterialR.attr.colorSecondaryContainer))
    contentDescription = listOf(title.text, count.text).joinToString()
    arrow.isInvisible = empty
    isFocusable = !empty
    if (empty) {
      setOnClickListener(null)
      isClickable = false
      background = null
      ViewCompat.setStateDescription(this, null)
      return
    }
    setBackgroundResource(context.getResourceIdByAttr(android.R.attr.selectableItemBackground))
    renderExpansion(isExpanded, animate = false)
    setOnClickListener {
      renderExpansion(!expanded, animate = true)
      toggle(expanded)
    }
  }

  private fun renderExpansion(value: Boolean, animate: Boolean) {
    expanded = value
    ViewCompat.setStateDescription(this, context.getString(if (value) R.string.a11y_state_expanded else R.string.a11y_state_collapsed))
    val angle = when {
      value -> 90f
      resources.configuration.layoutDirection == LAYOUT_DIRECTION_RTL -> 180f
      else -> 0f
    }
    arrow.animate().cancel()
    if (animate && ValueAnimator.areAnimatorsEnabled()) {
      arrow.animate().rotation(angle).setDuration(180).start()
    } else {
      arrow.rotation = angle
    }
  }
}
