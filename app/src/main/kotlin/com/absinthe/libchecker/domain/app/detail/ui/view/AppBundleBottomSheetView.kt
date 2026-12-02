package com.absinthe.libchecker.domain.app.detail.ui.view

import android.content.Context
import android.content.res.Configuration
import android.view.Gravity
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.model.AppBundleDisplayData
import com.absinthe.libchecker.domain.app.detail.model.AppBundleItem
import com.absinthe.libchecker.ui.adapter.BindOnlyAdapter
import com.absinthe.libchecker.ui.app.BottomSheetRecyclerView
import com.absinthe.libchecker.utils.extensions.dpToDimensionPixelSize
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.absinthe.libchecker.view.app.BottomSheetScaffoldView
import com.google.android.material.R as MaterialR

internal data class AppBundleFileRow(val item: AppBundleItem, val color: Int, val index: Int, val count: Int)

class AppBundleBottomSheetView(context: Context, onFileClick: (AppBundleItem) -> Unit) : BottomSheetScaffoldView(context) {

  private val fileList = BottomSheetRecyclerView(context).apply { configureVerticalList() }
  internal val fileLayout get() = fileList.layoutManager as LinearLayoutManager
  private val chart = AppBundleSizeChart(context)
  private val listHeader = LinearLayout(context).apply {
    orientation = VERTICAL
    setPaddingRelative(context.dpToDimensionPixelSize(16), context.dpToDimensionPixelSize(4), context.dpToDimensionPixelSize(16), 0)
  }
  private val columns = LinearLayout(context).apply {
    orientation = HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    isBaselineAligned = false
  }
  private val adapter = BindOnlyAdapter({ AppBundleItemView(it, onFileClick) }, AppBundleItemView::bind)
  private val palette = if (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES) {
    intArrayOf(0xffb99aff.toInt(), 0xff71c4ca.toInt(), 0xffefad78.toInt(), 0xff82b8f6.toInt(), 0xffd599c4.toInt(), 0xffa6be7a.toInt())
  } else {
    intArrayOf(0xff7649d8.toInt(), 0xff2d7b85.toInt(), 0xffde9356.toInt(), 0xff4988ce.toInt(), 0xffb876a1.toInt(), 0xff7d974e.toInt())
  }

  init {
    val inset = context.dpToDimensionPixelSize(16)
    setPadding(0, context.dpToDimensionPixelSize(10), 0, 0)
    (header.layoutParams as LayoutParams).apply {
      marginStart = inset
      marginEnd = inset
    }
    header.title.setText(R.string.app_bundle)

    listHeader.apply {
      layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
      addView(
        TextView(context).apply {
          setText(R.string.detail)
          setTextAppearance(context.getResourceIdByAttr(MaterialR.attr.textAppearanceTitleMedium))
          setTextColor(context.getColorByAttr(MaterialR.attr.colorOnSurface))
          ViewCompat.setAccessibilityHeading(this, true)
        },
        LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = context.dpToDimensionPixelSize(8) }
      )
    }
    adapter.setHeaderView(listHeader)
    columns.addView(
      fileList.apply {
        setPadding(0, 0, 0, context.dpToDimensionPixelSize(14))
        itemAnimator = null
        adapter = this@AppBundleBottomSheetView.adapter
      },
      LayoutParams(0, WRAP_CONTENT, 2f)
    )
    addContentView(columns)
  }

  override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
    val wide = MeasureSpec.getSize(widthMeasureSpec) >= 560 * resources.displayMetrics.density
    val chartParent = if (wide) columns else listHeader
    if (chart.parent !== chartParent) {
      (chart.parent as? ViewGroup)?.removeView(chart)
      val params = if (wide) {
        LayoutParams(0, WRAP_CONTENT, 1f).apply {
          marginStart = context.dpToDimensionPixelSize(16)
          bottomMargin = context.dpToDimensionPixelSize(14)
        }
      } else {
        LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = context.dpToDimensionPixelSize(16) }
      }
      chartParent.addView(chart, 0, params)
    }
    super.onMeasure(widthMeasureSpec, heightMeasureSpec)
  }

  fun bind(data: AppBundleDisplayData) {
    val rows = data.items.mapIndexed { index, item ->
      AppBundleFileRow(item, palette[index % palette.size], index, data.items.size)
    }
    chart.bind(data.totalSizeText, rows)
    adapter.setList(rows)
  }
}
