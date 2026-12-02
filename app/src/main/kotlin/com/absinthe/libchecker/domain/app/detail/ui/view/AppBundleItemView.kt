package com.absinthe.libchecker.domain.app.detail.ui.view

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.domain.app.detail.model.AppBundleItem
import com.absinthe.libchecker.utils.extensions.dpToDimensionPixelSize
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.view.app.SegmentedRowPressShape
import com.absinthe.libchecker.view.app.TextColumnRowView
import com.google.android.flexbox.AlignItems
import com.google.android.flexbox.FlexWrap
import com.google.android.flexbox.FlexboxLayout
import com.google.android.flexbox.JustifyContent
import com.google.android.material.R as MaterialR
import com.google.android.material.listitem.ListItemCardView
import com.google.android.material.listitem.ListItemLayout
import kotlin.math.roundToInt

class AppBundleItemView(context: Context, onFileClick: (AppBundleItem) -> Unit) : ListItemLayout(context) {

  private val card = ListItemCardView(context, null, MaterialR.attr.listItemCardViewSegmentedStyle)
  private var boundItem: AppBundleItem? = null
  private val clickBoundFile = OnClickListener { boundItem?.let(onFileClick) }
  private var pressShape: SegmentedRowPressShape? = null
  private val labels = FileLabels(context)
  private val size = AppCompatTextView(context).apply {
    textSize = 15f
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurface))
    gravity = Gravity.END
  }
  private val percent = AppCompatTextView(context).apply {
    textSize = 12f
    setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurfaceVariant))
    gravity = Gravity.END
  }

  init {
    layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    setPaddingRelative(context.dpToDimensionPixelSize(16), 0, context.dpToDimensionPixelSize(16), 0)
    val columns = FlexboxLayout(context).apply {
      flexWrap = FlexWrap.WRAP
      alignItems = AlignItems.FLEX_START
      justifyContent = JustifyContent.FLEX_END
      // Reserve space for the filename, and wrap the numbers as a unit when both columns cannot fit.
      addView(labels, FlexboxLayout.LayoutParams((labels.name.textSize * 7).roundToInt(), WRAP_CONTENT).apply { flexGrow = 1f })
      addView(
        LinearLayout(context).apply {
          orientation = LinearLayout.VERTICAL
          gravity = Gravity.END
          addView(size, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
          addView(percent, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        },
        FlexboxLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT)
      )
    }
    addView(
      card.apply {
        isSwipeEnabled = false
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        setCardBackgroundColor(context.getColorByAttr(MaterialR.attr.colorSurfaceContainerHigh))
        addView(columns, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
      },
      LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    )
    ViewCompat.setScreenReaderFocusable(this, true)
  }

  internal fun bind(row: AppBundleFileRow) {
    val fileChanged = boundItem?.sourceFile != row.item.sourceFile
    if (fileChanged) {
      cancelPendingInputEvents()
      isPressed = false
    }
    boundItem = row.item
    val canOpen = row.item.sourceFile != null
    setOnClickListener(if (canOpen) clickBoundFile else null)
    isClickable = canOpen
    isFocusable = canOpen
    // Let the segmented card draw its ripple for the clickable parent without intercepting taps.
    card.isClickable = false
    labels.name.text = row.item.nameText
    labels.kind.text = row.item.kindText
    labels.dot.setColor(row.color)
    size.text = row.item.sizeText
    percent.text = row.item.percentText
    contentDescription = row.item.contentDescription
    updateAppearance(row.index, row.count)
    val shape = pressShape ?: SegmentedRowPressShape(this, card).also { pressShape = it }
    shape.bind(row.index == 0, row.index == row.count - 1, hasActiveShape(), reset = fileChanged)
    setPaddingRelative(paddingStart, 0, paddingEnd, if (row.index < row.count - 1) context.dpToDimensionPixelSize(2) else 0)
  }

  override fun drawableStateChanged() {
    super.drawableStateChanged()
    pressShape?.setPressed(hasActiveShape())
  }

  override fun onDetachedFromWindow() {
    super.onDetachedFromWindow()
    pressShape?.finish()
  }

  private fun hasActiveShape() = isClickable && (isPressed || isHovered || isFocused)

  private class FileLabels(context: Context) : TextColumnRowView(context) {
    val dot = GradientDrawable().apply { shape = GradientDrawable.OVAL }
    val name = addTextLine {
      textSize = 15f
      setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurface))
      maxLines = 2
      ellipsize = TextUtils.TruncateAt.END
    }
    val kind = addTextLine {
      textSize = 12f
      setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurfaceVariant))
    }

    init {
      setPaddingRelative(0, 0, context.dpToDimensionPixelSize(8), 0)
      val marker = View(context).apply {
        background = dot
        layoutParams = LayoutParams(context.dpToDimensionPixelSize(8), context.dpToDimensionPixelSize(8))
      }
      setLeadingView(marker, context.dpToDimensionPixelSize(10))
      (marker.layoutParams as LayoutParams).apply {
        gravity = Gravity.TOP
        topMargin = (name.lineHeight - context.dpToDimensionPixelSize(8)) / 2
      }
    }
  }
}
