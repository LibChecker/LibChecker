package com.absinthe.libchecker.domain.home.ui.view

import android.view.View
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.view.children
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.home.model.HomeToolbarTitleState
import com.absinthe.libchecker.utils.extensions.dpToDimensionPixelSize
import com.absinthe.libchecker.view.app.ToolbarConnectionLoadingView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeToolbarTitleViewInstrumentedTest {
  @Test
  fun longTitleLeavesRoomForLoadingAndUpdatesWhenTheTabChanges() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.runOnMainSync {
      val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
      val toolbar = HomeToolbarTitleView(context).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
      val title = toolbar.children.filterIsInstance<TextView>().single()
      val loading = toolbar.children.filterIsInstance<ToolbarConnectionLoadingView>().single()
      val width = View.MeasureSpec.makeMeasureSpec(context.dpToDimensionPixelSize(160), View.MeasureSpec.EXACTLY)
      val height = View.MeasureSpec.makeMeasureSpec(context.dpToDimensionPixelSize(56), View.MeasureSpec.AT_MOST)
      fun render(state: HomeToolbarTitleState) {
        toolbar.bind(state)
        toolbar.measure(width, height)
        toolbar.layout(0, 0, toolbar.measuredWidth, toolbar.measuredHeight)
      }

      val longTitle = HomeToolbarTitleState("Applications ".repeat(10))
      render(longTitle)
      assertEquals(View.GONE, loading.visibility)
      val fullTitleWidth = title.width
      render(longTitle.withLoading(true))
      assertEquals(View.VISIBLE, loading.visibility)
      assertTrue(title.layout.getEllipsisCount(0) > 0)
      assertTrue(title.width < fullTitleWidth && title.right <= loading.left && loading.right <= toolbar.width)
      render(HomeToolbarTitleState("Apps", isLoading = true))
      assertEquals("Apps", title.text.toString())
      assertEquals(0, title.layout.getEllipsisCount(0))
    }
  }
}
