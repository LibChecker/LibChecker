package com.absinthe.libchecker.ui.preference.view

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.ui.preference.model.PreferenceItemGroupPosition
import com.absinthe.libchecker.ui.preference.model.PreferenceItemRenderState
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PreferenceBadgeInstrumentedTest {
  @Test
  fun updateDotFitsInsideIconFrameOnFirstBindAndReuse() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.runOnMainSync {
      val context = ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme).apply {
        theme.applyStyle(R.style.ThemeOverlay, true)
      }
      val state = PreferenceItemRenderState(
        preferenceKey = "rules",
        title = "Rules",
        summary = null,
        toggleChecked = null,
        showChevron = false,
        badgeDescription = "Update",
        groupPosition = PreferenceItemGroupPosition.SINGLE
      )
      for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
        val item = LayoutInflater.from(context)
          .inflate(R.layout.preference_m3e, FrameLayout(context), false) as PreferenceItemView
        val frame = item.findViewById<FrameLayout>(R.id.icon_frame)
        frame.layoutDirection = direction
        // The icon is empty so only the badge contributes pixels.
        fun render(visible: Boolean): List<Int> {
          item.bind(if (visible) state else state.copy(preferenceKey = "other", badgeDescription = null))
          val size = View.MeasureSpec.makeMeasureSpec(frame.layoutParams.width, View.MeasureSpec.EXACTLY)
          frame.measure(size, size)
          frame.layout(0, 0, frame.measuredWidth, frame.measuredHeight)
          val bitmap = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
          frame.draw(Canvas(bitmap))
          return (0 until frame.width * frame.height).filter {
            Color.alpha(bitmap.getPixel(it % frame.width, it / frame.width)) > 0
          }
        }
        repeat(2) {
          val pixels = render(true)
          assertTrue(pixels.isNotEmpty())
          val xs = pixels.map { it % frame.width }
          val ys = pixels.map { it / frame.width }
          assertTrue(ys.min() > 0 && ys.max() < frame.height / 2)
          assertTrue(xs.min() > 0 && xs.max() < frame.width - 1)
          assertTrue(if (direction == View.LAYOUT_DIRECTION_LTR) xs.min() > frame.width / 2 else xs.max() < frame.width / 2)
          assertTrue(render(false).isEmpty())
        }
        // Recycle the row before the pending layout callback runs.
        frame.findViewById<View>(android.R.id.icon).requestLayout()
        item.bind(state)
        assertTrue(render(false).isEmpty())
      }
    }
  }
}
