package com.absinthe.libchecker.domain.app.detail.ui.view

import android.view.ContextThemeWrapper
import android.view.View
import androidx.core.view.descendants
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightContent
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightField
import com.absinthe.libchecker.domain.app.detail.insight.LibraryInsightUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryInsightVisibilityInstrumentedTest {
  @Test
  fun onlySuccessfulDetectionAddsHeightToLibraryHeader() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.runOnMainSync {
      val sheet = LibDetailBottomSheetView(ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme))
      val card = sheet.descendants.filterIsInstance<LibraryExtraInfoCardView>().single()
      val header = card.parent as View
      fun headerHeight(): Int {
        header.measure(
          View.MeasureSpec.makeMeasureSpec(sheet.resources.displayMetrics.widthPixels, View.MeasureSpec.AT_MOST),
          View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        return header.measuredHeight
      }

      val initialHeight = headerHeight()
      sheet.renderLibraryInsight(LibraryInsightUiState.Loading)
      assertEquals(initialHeight, headerHeight())
      val version = LibraryInsightField("Version", listOf("1.2.3"), 1)
      sheet.renderLibraryInsight(LibraryInsightUiState.Content(LibraryInsightContent("fixture", listOf(version), emptyList())))
      assertEquals(View.VISIBLE, card.visibility)
      assertTrue(headerHeight() > initialHeight)

      sheet.renderLibraryInsight(LibraryInsightUiState.Unavailable)
      assertEquals(View.GONE, card.visibility)
      assertFalse(card.isClickable)
      assertEquals(initialHeight, headerHeight())
    }
  }
}
