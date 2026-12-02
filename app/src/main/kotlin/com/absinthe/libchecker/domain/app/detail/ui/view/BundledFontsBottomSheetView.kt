package com.absinthe.libchecker.domain.app.detail.ui.view

import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.model.BundledFontPreview
import com.absinthe.libchecker.ui.adapter.BindOnlyAdapter
import com.absinthe.libchecker.ui.app.BottomSheetRecyclerView
import com.absinthe.libchecker.utils.apk.font.BundledFontEntry
import com.absinthe.libchecker.utils.apk.font.FontCategory
import com.absinthe.libchecker.utils.apk.font.FontFaceMetadata
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.absinthe.libchecker.view.app.BottomSheetScaffoldView
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import com.google.android.material.divider.MaterialDividerItemDecoration
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class BundledFontsBottomSheetView(context: Context) : BottomSheetScaffoldView(context) {
  private val list = BottomSheetRecyclerView(context).apply {
    configureVerticalList()
    layoutParams = LayoutParams(MATCH_PARENT, WRAP_CONTENT)
    setPadding(0, 0, 0, 12.dp)
    itemAnimator = null
  }

  init {
    setPadding(16.dp, 12.dp, 16.dp, 0)
    header.title.setText(R.string.string_bundled_fonts)
    ViewCompat.setAccessibilityHeading(header.title, true)
    addFullWidthList(list)
    list.addItemDecoration(
      MaterialDividerItemDecoration(context, RecyclerView.VERTICAL).apply {
        dividerColor = MaterialColors.compositeARGBWithAlpha(dividerColor, 0x99)
        dividerInsetStart = list.paddingStart
        dividerInsetEnd = list.paddingEnd
        isLastItemDecorated = false
      }
    )
  }

  internal fun bind(entries: List<BundledFontEntry>, scope: CoroutineScope, load: suspend (BundledFontEntry) -> BundledFontPreview) {
    list.adapter = BindOnlyAdapter(
      { FontRow(it, scope, load) },
      FontRow::bind
    ).apply { setList(entries) }
  }

  private class FontRow(
    context: Context,
    private val scope: CoroutineScope,
    private val load: suspend (BundledFontEntry) -> BundledFontPreview
  ) : LinearLayout(context) {
    private val name = TextView(context).apply {
      setTextAppearance(context.getResourceIdByAttr(MaterialR.attr.textAppearanceTitleMedium))
      setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurface))
      maxLines = 2
      ellipsize = TextUtils.TruncateAt.END
    }
    private val path = detailText().apply {
      textDirection = TEXT_DIRECTION_LTR
      textAlignment = TEXT_ALIGNMENT_VIEW_START
    }
    private val attributes = detailText()
    private val weightFormat = NumberFormat.getNumberInstance(resources.configuration.locales[0]).apply {
      isGroupingUsed = false
      maximumFractionDigits = 2
    }
    private val sample = TextView(context).apply {
      textSize = SAMPLE_SIZE_SP
      minHeight = paint.fontMetricsInt.run { bottom - top }
      gravity = Gravity.CENTER_VERTICAL
      maxLines = 2
      ellipsize = TextUtils.TruncateAt.END
    }
    private var pendingPreview: BundledFontEntry? = null
    private var job: Job? = null

    init {
      orientation = VERTICAL
      layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
      setPaddingRelative(0, 12.dp, 0, 12.dp)
      addView(name)
      addView(sample, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { setMargins(0, 4.dp, 0, 4.dp) })
      addView(attributes)
      addView(path)
    }

    fun bind(item: BundledFontEntry) {
      job?.cancel()
      pendingPreview = item
      val filename = item.entryName.substringAfterLast('/')
      name.text = if (item.faceIndex > 0) "$filename #${item.faceIndex + 1}" else filename
      path.text = item.entryName
      attributes.text = fileFormat(item)
      status(R.string.loading)
      if (isAttachedToWindow) loadPreview()
    }

    override fun onAttachedToWindow() {
      super.onAttachedToWindow()
      loadPreview()
    }

    override fun onDetachedFromWindow() {
      job?.cancel()
      if (pendingPreview != null) status(R.string.loading)
      super.onDetachedFromWindow()
    }

    private fun loadPreview() {
      val item = pendingPreview ?: return
      job = scope.launch {
        val preview = load(item)
        val metadata = preview.metadata
        metadata?.name?.let { name.text = it }
        attributes.text = describe(item, metadata)
        if (preview.typeface == null || metadata?.sample == null) {
          status(R.string.bundled_font_preview_unavailable)
        } else {
          sample.setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurface))
          sample.textSize = SAMPLE_SIZE_SP
          sample.typeface = preview.typeface
          sample.letterSpacing = if (metadata.isIconSample) ICON_LETTER_SPACING_EM else 0f
          sample.text = metadata.sample
          pendingPreview = null
        }
      }
    }

    private fun detailText() = TextView(context).apply {
      setTextAppearance(context.getResourceIdByAttr(MaterialR.attr.textAppearanceBodySmall))
      setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurfaceVariant))
    }

    private fun fileFormat(item: BundledFontEntry) = item.entryName.substringAfterLast('.').uppercase(Locale.ROOT)

    private fun describe(item: BundledFontEntry, metadata: FontFaceMetadata?): String = buildList {
      add(fileFormat(item))
      metadata?.category?.let { category ->
        val label = when (category) {
          FontCategory.SERIF -> R.string.bundled_font_serif
          FontCategory.SANS_SERIF -> R.string.bundled_font_sans_serif
          FontCategory.MONOSPACE -> R.string.bundled_font_monospace
          FontCategory.SCRIPT -> R.string.bundled_font_script
          FontCategory.DECORATIVE -> R.string.bundled_font_decorative
          FontCategory.SYMBOL -> R.string.bundled_font_symbol
        }
        add(context.getString(label))
      }
      if (metadata?.isVariable == true) add(context.getString(R.string.bundled_font_variable))
      val weight = metadata?.weight
      val range = metadata?.weightRange
      add(
        when {
          weight == null -> context.getString(R.string.bundled_font_weight_unknown)

          range == null -> context.getString(R.string.bundled_font_weight, weightFormat.format(weight))

          else -> context.getString(
            R.string.bundled_font_variable_weight,
            weightFormat.format(weight),
            weightFormat.format(range.start),
            weightFormat.format(range.endInclusive)
          )
        }
      )
    }.joinToString(" · ")

    private fun status(text: Int) {
      sample.typeface = Typeface.DEFAULT
      sample.letterSpacing = 0f
      sample.setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurfaceVariant))
      sample.textSize = 16f
      sample.setText(text)
    }

    private companion object {
      const val SAMPLE_SIZE_SP = 26f
      const val ICON_LETTER_SPACING_EM = 0.125f
    }
  }
}
