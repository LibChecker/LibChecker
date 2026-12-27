package com.absinthe.libchecker.domain.snapshot.comparison.ui.view

import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.widget.LinearLayout
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.snapshot.comparison.model.ComparisonDashboardSideState
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.fullWidthParams
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getResourceIdByAttr
import com.absinthe.libchecker.utils.extensions.styledTextView

class ComparisonDashboardHalfView(
  context: Context,
  horizontalGravity: Int
) : LinearLayout(context) {

  private val tvSnapshotTimestampTitle =
    context.styledTextView(R.style.TextView_SansSerif).apply {
      layoutParams = fullWidthParams(::LayoutParams)
      text = context.getString(R.string.snapshot_current_timestamp)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
    }

  private val tvSnapshotTimestampText =
    context.styledTextView(R.style.TextView_SansSerifBlack).apply {
      layoutParams = fullWidthParams(::LayoutParams)
      setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurface))
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
      text = context.getString(R.string.album_click_to_choose)
      maxLines = 1
      ellipsize = TextUtils.TruncateAt.MIDDLE
    }

  private val tvSnapshotAppsCountTitle =
    context.styledTextView(R.style.TextView_SansSerif).apply {
      layoutParams = fullWidthParams(::LayoutParams).also {
        it.topMargin = 5.dp
      }
      text = context.getString(R.string.comparison_snapshot_apps_count)
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
    }

  private val tvSnapshotAppsCountText =
    context.styledTextView(R.style.TextView_SansSerifBlack).apply {
      layoutParams = fullWidthParams(::LayoutParams)
      setTextColor(context.getColorByAttr(com.google.android.material.R.attr.colorOnSurface))
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
      // noinspection AndroidLintSetTextI18n
      text = "0"
    }

  init {
    orientation = VERTICAL
    tvSnapshotTimestampTitle.gravity = horizontalGravity
    tvSnapshotTimestampText.gravity = horizontalGravity
    tvSnapshotAppsCountTitle.gravity = horizontalGravity
    tvSnapshotAppsCountText.gravity = horizontalGravity
    addView(tvSnapshotTimestampTitle)
    addView(tvSnapshotTimestampText)
    addView(tvSnapshotAppsCountTitle)
    addView(tvSnapshotAppsCountText)
    setBackgroundResource(context.getResourceIdByAttr(android.R.attr.selectableItemBackgroundBorderless))
  }

  internal fun bind(sideState: ComparisonDashboardSideState) {
    tvSnapshotTimestampText.text = sideState.timestampText
    tvSnapshotAppsCountText.text = sideState.appsCountText
    contentDescription = sideState.contentDescription
  }
}
