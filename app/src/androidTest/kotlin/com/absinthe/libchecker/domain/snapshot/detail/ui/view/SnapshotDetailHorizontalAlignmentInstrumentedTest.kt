package com.absinthe.libchecker.domain.snapshot.detail.ui.view

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailItemDisplayData
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailItemStatusDisplayData
import com.absinthe.libchecker.domain.snapshot.model.ADDED
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDetailItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SnapshotDetailHorizontalAlignmentInstrumentedTest {

  @Test
  fun alignsExpansionArrowWithVisibleStatusIndicatorStart() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()

    instrumentation.runOnMainSync {
      val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
      val titleView = SnapshotDetailTitleView(context)
      val widthSpec = View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY)
      val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)

      titleView.measure(widthSpec, heightSpec)
      titleView.layout(0, 0, titleView.measuredWidth, titleView.measuredHeight)

      val titleText = titleView.getChildAt(TITLE_TEXT_CHILD_INDEX)
      val expansionArrow = titleView.getChildAt(EXPANSION_ARROW_CHILD_INDEX)
      assertTrue(expansionArrow.left < titleText.left)

      listOf(
        R.drawable.ic_add to R.string.snapshot_indicator_added,
        R.drawable.ic_changed to R.string.snapshot_indicator_changed,
        R.drawable.ic_move to R.string.snapshot_indicator_moved,
        R.drawable.ic_remove to R.string.snapshot_indicator_removed
      ).forEach { (iconRes, statusLabelRes) ->
        val itemView = SnapshotDetailItemView(context)
        itemView.render(
          SnapshotDetailItemDisplayData(
            item = SnapshotDetailItem("Item", "Item", "", ADDED, NATIVE),
            title = "Item",
            extra = "",
            status = SnapshotDetailItemStatusDisplayData(iconRes, R.color.snapshot_status_added, statusLabelRes),
            description = "Snapshot item",
            reportText = "Item",
            ruleChip = null
          )
        )
        itemView.measure(widthSpec, heightSpec)
        itemView.layout(0, 0, itemView.measuredWidth, itemView.measuredHeight)

        val statusIndicator = itemView.getChildAt(STATUS_INDICATOR_CHILD_INDEX)
        val bitmap = Bitmap.createBitmap(statusIndicator.width, statusIndicator.height, Bitmap.Config.ARGB_8888)
        statusIndicator.draw(Canvas(bitmap))
        val firstVisibleColumn = (0 until bitmap.width).first { x ->
          (0 until bitmap.height).any { y -> Color.alpha(bitmap.getPixel(x, y)) >= 128 }
        }
        assertEquals(expansionArrow.x, statusIndicator.x + firstVisibleColumn, 1f)
      }
    }
  }

  private companion object {
    const val TITLE_TEXT_CHILD_INDEX = 0
    const val EXPANSION_ARROW_CHILD_INDEX = 2
    const val STATUS_INDICATOR_CHILD_INDEX = 1
  }
}
