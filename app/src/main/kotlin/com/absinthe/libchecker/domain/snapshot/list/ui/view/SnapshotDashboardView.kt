package com.absinthe.libchecker.domain.snapshot.list.ui.view

import android.content.Context
import android.graphics.Rect
import android.view.TouchDelegate
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.AppCompatImageView
import androidx.core.view.children
import androidx.core.view.marginTop
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.snapshot.detail.ui.view.SnapshotTypeIndicatorView
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotDashboardDisplayData
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotSystemPropDisplayData
import com.absinthe.libchecker.ui.adapter.BindOnlyAdapter
import com.absinthe.libchecker.utils.extensions.applyDiffuseElevation
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.fullWidthParams
import com.absinthe.libchecker.utils.extensions.getColor
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getColorStateListByAttr
import com.absinthe.libchecker.utils.extensions.getDimensionPixelSize
import com.absinthe.libchecker.utils.extensions.getDrawable
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.absinthe.libchecker.utils.extensions.isRtl
import com.absinthe.libchecker.utils.extensions.setSmoothRoundCorner
import com.absinthe.libchecker.utils.extensions.styledTextView
import com.absinthe.libchecker.utils.extensions.wrapContentParams
import com.absinthe.libchecker.view.AViewGroup
import com.absinthe.libraries.utils.utils.AntiShakeUtils
import com.google.android.material.card.MaterialCardView

class SnapshotDashboardView(context: Context) : MaterialCardView(context, null, R.style.AlbumMaterialCard) {

  private val cardRadius = 12.dp

  private val container = SnapshotDashboardContainerView(context).apply {
    val padding = context.getDimensionPixelSize(R.dimen.normal_padding)
    setPadding(padding, padding, padding, padding)
    clipToPadding = false
  }

  init {
    layoutParams = fullWidthParams(ViewGroup::LayoutParams)
    setSmoothRoundCorner(cardRadius)
    applyDiffuseElevation()
    setCardBackgroundColor(context.getColorStateListByAttr(com.google.android.material.R.attr.colorSurfaceContainerHigh))
    addView(container)
  }

  fun bind(
    data: SnapshotDashboardDisplayData,
    onOpenActions: () -> Unit,
    onChangeTimestamp: () -> Unit
  ) {
    setOnClickListener { onOpenActions() }
    container.bind(data, onChangeTimestamp)
    contentDescription = data.contentDescription
  }

  private inner class SnapshotDashboardContainerView(context: Context) : AViewGroup(context) {

    private val tvSnapshotTimestampTitle =
      context.styledTextView(R.style.TextView_SansSerif).apply {
        layoutParams = wrapContentParams(::LayoutParams)
        text = context.getString(R.string.snapshot_current_timestamp)
      }

    private val tvSnapshotTimestampText =
      context.styledTextView(R.style.TextView_SansSerifBlack).apply {
        layoutParams = wrapContentParams(::LayoutParams)
        setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurface))
        setBackgroundResource(context.getResourceIdByAttr(android.R.attr.selectableItemBackgroundBorderless))
      }

    private val arrow = AppCompatImageView(context).apply {
      layoutParams = wrapContentParams(::LayoutParams)
      setImageResource(R.drawable.ic_arrow_drop_down)
      contentDescription = context.getString(R.string.snapshot_current_timestamp)
      setBackgroundResource(context.getResourceIdByAttr(android.R.attr.selectableItemBackgroundBorderless))
    }

    private val tvSnapshotAppsCountTitle =
      context.styledTextView(R.style.TextView_SansSerif).apply {
        layoutParams = wrapContentParams(::LayoutParams).also {
          it.topMargin = 5.dp
        }
        text = context.getString(R.string.snapshot_apps_count)
      }

    private val tvSnapshotAppsCountText =
      context.styledTextView(R.style.TextView_SansSerifBlack).apply {
        layoutParams = wrapContentParams(::LayoutParams)
        setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurface))
      }

    private val timestampViews = listOf<View>(
      tvSnapshotTimestampTitle,
      tvSnapshotTimestampText,
      arrow,
      tvSnapshotAppsCountTitle,
      tvSnapshotAppsCountText
    )

    private val systemPropAdapter =
      BindOnlyAdapter<SnapshotSystemPropDisplayData, SystemPropItemView>(
        viewFactory = { context ->
          SystemPropItemView(context).apply {
            layoutParams = fullWidthParams(ViewGroup::LayoutParams)
          }
        },
        bindView = { item ->
          tvTitle.text = item.label
          tvText.text = item.displayValue
          contentDescription = item.description
        }
      )

    private val propsRecyclerView = object : RecyclerView(context) {
      override fun onTouchEvent(event: android.view.MotionEvent): Boolean = false
    }.apply {
      layoutParams = fullWidthParams(::LayoutParams)
      setHasFixedSize(true)
      isNestedScrollingEnabled = false
      adapter = systemPropAdapter
      overScrollMode = OVER_SCROLL_NEVER
      layoutManager = object : LinearLayoutManager(context, RecyclerView.VERTICAL, false) {
        override fun canScrollVertically(): Boolean = false
      }
    }

    fun bind(
      data: SnapshotDashboardDisplayData,
      onChangeTimestamp: () -> Unit
    ) {
      tvSnapshotTimestampText.text = data.timestampText
      tvSnapshotAppsCountText.text = data.appsCountText
      tvSnapshotTimestampText.contentDescription = data.timestampContentDescription
      arrow.contentDescription = data.timestampContentDescription
      val timestampClickListener = View.OnClickListener {
        if (!AntiShakeUtils.isInvalidClick(it)) {
          onChangeTimestamp()
        }
      }
      tvSnapshotTimestampText.setOnClickListener(timestampClickListener)
      arrow.setOnClickListener(timestampClickListener)
      post { systemPropAdapter.setList(data.systemProps) }
    }

    private val addedIndicator = SnapshotTypeIndicatorView(context).apply {
      setIndicatorInfo(
        context.getString(R.string.snapshot_indicator_added),
        R.drawable.ic_add.getDrawable(context),
        R.color.material_green_300.getColor(context)
      )
    }

    private val removedIndicator = SnapshotTypeIndicatorView(context).apply {
      setIndicatorInfo(
        context.getString(R.string.snapshot_indicator_removed),
        R.drawable.ic_remove.getDrawable(context),
        R.color.material_red_300.getColor(context)
      )
    }

    private val changedIndicator = SnapshotTypeIndicatorView(context).apply {
      setIndicatorInfo(
        context.getString(R.string.snapshot_indicator_changed),
        R.drawable.ic_changed.getDrawable(context),
        R.color.material_yellow_300.getColor(context)
      )
    }

    private val movedIndicator = SnapshotTypeIndicatorView(context).apply {
      setIndicatorInfo(
        context.getString(R.string.snapshot_indicator_moved),
        R.drawable.ic_move.getDrawable(context),
        R.color.material_blue_300.getColor(context)
      )
    }

    private val indicators = listOf(addedIndicator, removedIndicator, changedIndicator, movedIndicator)
    private val widestIndicator get() = indicators.maxBy { it.measuredWidth }

    init {
      background = null
      timestampViews.forEach { addView(it) }
      addView(propsRecyclerView)
      indicators.forEach { addView(it) }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
      super.onMeasure(widthMeasureSpec, heightMeasureSpec)
      children.forEach { it.autoMeasure() }
      val indicatorsHeight = addedIndicator.measuredHeight * 4
      val textWidth = measuredWidth - paddingStart - paddingEnd - widestIndicator.measuredWidth
      if (tvSnapshotTimestampTitle.measuredWidth > textWidth) {
        tvSnapshotTimestampTitle.measure(
          textWidth.toExactlyMeasureSpec(),
          tvSnapshotTimestampTitle.defaultHeightMeasureSpec(this)
        )
      }
      if (tvSnapshotAppsCountTitle.measuredWidth > textWidth) {
        tvSnapshotAppsCountTitle.measure(
          textWidth.toExactlyMeasureSpec(),
          tvSnapshotAppsCountTitle.defaultHeightMeasureSpec(this)
        )
      }

      setMeasuredDimension(
        measuredWidth,
        (
          tvSnapshotTimestampTitle.measuredHeight +
            tvSnapshotTimestampText.measuredHeight +
            tvSnapshotAppsCountTitle.marginTop +
            tvSnapshotAppsCountTitle.measuredHeight +
            tvSnapshotAppsCountText.measuredHeight +
            propsRecyclerView.measuredHeight
          ).coerceAtLeast(indicatorsHeight) +
          paddingTop +
          paddingBottom
      )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
      tvSnapshotTimestampTitle.layout(paddingStart, paddingTop)
      tvSnapshotTimestampText.layout(paddingStart, tvSnapshotTimestampTitle.bottom)
      arrow.layout(
        paddingStart + tvSnapshotTimestampText.measuredWidth,
        arrow.toViewVerticalCenter(tvSnapshotTimestampText)
      )
      tvSnapshotAppsCountTitle.layout(
        paddingStart,
        tvSnapshotTimestampText.bottom + tvSnapshotAppsCountTitle.marginTop
      )
      tvSnapshotAppsCountText.layout(paddingStart, tvSnapshotAppsCountTitle.bottom)
      propsRecyclerView.layout(paddingStart, tvSnapshotAppsCountText.bottom)
      addedIndicator.layout(paddingEnd, paddingTop, fromRight = true)
      removedIndicator.layout(paddingEnd, addedIndicator.bottom, fromRight = true)
      changedIndicator.layout(paddingEnd, removedIndicator.bottom, fromRight = true)
      movedIndicator.layout(paddingEnd, changedIndicator.bottom, fromRight = true)

      val bounds = Rect()
      timestampViews.forEach { bounds.union(it.left, it.top, it.right, it.bottom) }
      if (isRtl()) {
        bounds.left = maxOf(bounds.left, widestIndicator.right)
      } else {
        bounds.right = minOf(bounds.right, widestIndicator.left)
      }
      touchDelegate = TouchDelegate(bounds, tvSnapshotTimestampText)
    }
  }
}
