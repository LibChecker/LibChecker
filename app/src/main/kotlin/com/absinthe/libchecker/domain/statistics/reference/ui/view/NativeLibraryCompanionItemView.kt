package com.absinthe.libchecker.domain.statistics.reference.ui.view

import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TableRow
import androidx.annotation.StringRes
import androidx.appcompat.widget.AppCompatImageView
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.view.isInvisible
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.domain.statistics.reference.model.NativeLibraryCompanion
import com.absinthe.libchecker.domain.statistics.reference.model.resolveReferenceIcon
import com.absinthe.libchecker.utils.extensions.copyToClipboard
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getDimensionPixelSize
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.google.android.material.R as MaterialR
import com.google.android.material.progressindicator.LinearProgressIndicator

internal fun categoryTitle(type: Int) = when (type) {
  ACTIVITY -> R.string.ref_category_activity
  RECEIVER -> R.string.ref_category_br
  PROVIDER -> R.string.ref_category_cp
  NATIVE -> R.string.ref_category_native
  else -> R.string.ref_category_service
}

private fun Context.ratio(hits: Int, total: Int): String {
  if (total == 0) return getString(R.string.chart_no_data)
  return String.format(resources.configuration.locales[0], "%d / %d", hits, total)
}

internal fun NativeLibraryCompanion.counts(context: Context): String = with(context) {
  listOf(
    getString(R.string.lib_reference_companions_with),
    ratio(withBoth.size, libraryAppCount),
    getString(R.string.lib_reference_companions_without),
    ratio(componentOnly.size, otherAppCount)
  ).joinToString()
}

class NativeLibraryCompanionItemView(context: Context) : LinearLayout(context) {
  private val icon = AppCompatImageView(context).apply {
    val size = context.getDimensionPixelSize(R.dimen.lib_reference_icon_size)
    layoutParams = LayoutParams(size, size)
    scaleType = ImageView.ScaleType.CENTER_INSIDE
    setBackgroundResource(R.drawable.bg_circle_secondary_container)
  }
  private val label = AppCompatTextView(context).apply {
    setTextAppearance(R.style.TextView_SansSerifMedium)
    setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurface))
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.MIDDLE
  }
  private val description = AppCompatTextView(context).apply {
    setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurfaceVariant))
    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.MIDDLE
  }
  private val shares = ComponentSharesView(context)

  init {
    orientation = VERTICAL
    layoutParams = ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    setPadding(20.dp, 10.dp, 20.dp, 10.dp)
    setBackgroundResource(context.getResourceIdByAttr(android.R.attr.selectableItemBackground))
    addView(
      LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(icon)
        addView(
          LinearLayout(context).apply {
            orientation = VERTICAL
            setPaddingRelative(12.dp, 0, 4.dp, 0)
            addView(label)
            addView(description)
          },
          LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        )
        addView(
          AppCompatImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right)
            drawable.mutate().isAutoMirrored = true
          }
        )
      }
    )
    addView(shares)
  }

  fun bind(companion: NativeLibraryCompanion) {
    icon.setImageResource(resolveReferenceIcon(companion.name, companion.type, companion.rule))
    label.text = companion.rule?.label ?: companion.name.substringAfterLast('.')
    val category = context.getString(categoryTitle(companion.type))
    description.text = listOf(category, companion.name).joinToString(" · ")
    shares.bind(companion)
    contentDescription = listOf(label.text, category, companion.name, companion.counts(context)).joinToString()
    setOnLongClickListener {
      context.copyToClipboard(companion.name)
      true
    }
  }
}

internal class ComponentSharesView(context: Context) : TableLayout(context) {
  private val withLibrary = Share(context, R.string.lib_reference_companions_with, androidx.appcompat.R.attr.colorPrimary)
  private val without = Share(context, R.string.lib_reference_companions_without, MaterialR.attr.colorOnSurfaceVariant)

  init {
    setPadding(0, 6.dp, 0, 0)
    importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    setColumnStretchable(1, true)
    setColumnShrinkable(0, true)
    addView(withLibrary)
    addView(without)
  }

  fun bind(companion: NativeLibraryCompanion) {
    withLibrary.bind(companion.withBoth.size, companion.libraryAppCount)
    without.bind(companion.componentOnly.size, companion.otherAppCount)
  }

  private class Share(context: Context, @StringRes title: Int, color: Int) : TableRow(context) {
    private val tint = context.getColorByAttr(color)
    private val bar = LinearProgressIndicator(context).apply {
      importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
      isIndeterminate = false
      max = 10000
      setIndicatorColor(tint)
      trackColor = context.getColorByAttr(MaterialR.attr.colorSurfaceContainerHighest)
      trackThickness = 6.dp
      trackCornerRadius = 3.dp
      indicatorDirection = LinearProgressIndicator.INDICATOR_DIRECTION_START_TO_END
    }
    private val count = caption().apply {
      gravity = Gravity.END
      setTextColor(tint)
      fontFeatureSettings = "tnum"
      minEms = 4
    }

    init {
      gravity = Gravity.CENTER_VERTICAL
      minimumHeight = 22.dp
      addView(caption().apply { setText(title) })
      addView(bar, LayoutParams(0, LayoutParams.WRAP_CONTENT).apply { setMargins(10.dp, 0, 10.dp, 0) })
      addView(count)
    }

    private fun caption() = AppCompatTextView(context).apply {
      setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurfaceVariant))
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
    }

    fun bind(hits: Int, total: Int) {
      bar.isInvisible = total == 0
      bar.progress = if (total == 0) 0 else (hits.toLong() * bar.max / total).toInt()
      count.text = context.ratio(hits, total)
    }
  }
}
