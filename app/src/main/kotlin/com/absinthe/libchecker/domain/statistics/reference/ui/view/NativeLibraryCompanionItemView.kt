package com.absinthe.libchecker.domain.statistics.reference.ui.view

import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.appcompat.widget.AppCompatImageView
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.domain.statistics.reference.model.NativeLibraryCompanion
import com.absinthe.libchecker.domain.statistics.reference.model.resolveReferenceIcon
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getDimensionPixelSize
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.absinthe.libchecker.view.app.TextColumnRowView

class NativeLibraryCompanionItemView(context: Context) : TextColumnRowView(context) {

  private val icon = AppCompatImageView(context).apply {
    val size = context.getDimensionPixelSize(R.dimen.lib_reference_icon_size)
    layoutParams = ViewGroup.LayoutParams(size, size)
    scaleType = ImageView.ScaleType.CENTER_INSIDE
    setBackgroundResource(R.drawable.bg_circle_secondary_container)
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
  }
  private val label = addTextLine(R.style.TextView_SansSerifMedium) {
    setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurface))
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.MIDDLE
  }
  private val componentName = addTextLine(R.style.TextView_SansSerif) {
    setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    maxLines = 2
    ellipsize = TextUtils.TruncateAt.MIDDLE
  }
  private val category = addTextLine(R.style.TextView_SansSerif) {
    setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant))
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
  }
  private val counts = addTextLine(R.style.TextView_SansSerifMedium) {
    setTextColor(context.getColorByAttr(androidx.appcompat.R.attr.colorPrimary))
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
  }

  init {
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    setPadding(24.dp, 8.dp, 24.dp, 8.dp)
    setBackgroundResource(context.getResourceIdByAttr(android.R.attr.selectableItemBackground))
    setLeadingView(icon)
  }

  fun bind(companion: NativeLibraryCompanion) {
    icon.setImageResource(resolveReferenceIcon(companion.name, companion.type, companion.rule))
    label.text = companion.rule?.label ?: companion.name.substringAfterLast('.')
    componentName.text = companion.name
    category.setText(
      when (companion.type) {
        ACTIVITY -> R.string.ref_category_activity
        RECEIVER -> R.string.ref_category_br
        PROVIDER -> R.string.ref_category_cp
        else -> R.string.ref_category_service
      }
    )
    counts.text = context.getString(
      R.string.lib_reference_companions_counts,
      companion.withBoth.size,
      companion.libraryAppCount,
      companion.componentOnly.size,
      companion.otherAppCount
    )
    contentDescription = listOf(label, componentName, category, counts).joinToString { it.text }
  }
}
