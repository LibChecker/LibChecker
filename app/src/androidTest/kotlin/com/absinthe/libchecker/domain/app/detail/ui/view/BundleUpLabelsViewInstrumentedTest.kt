package com.absinthe.libchecker.domain.app.detail.ui.view

import android.animation.ValueAnimator
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.snapshot.track.ui.TrackActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BundleUpLabelsViewInstrumentedTest {
  @Test
  fun widthFollowsAndReversesSuddenCollapseTargets() = runBlocking {
    assumeTrue("Width animation is disabled on this device", ValueAnimator.areAnimatorsEnabled())
    ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
      lateinit var labels: BundleUpLabelsView
      scenario.onActivity { activity ->
        val button = activity.layoutInflater.inflate(R.layout.layout_bundle_up_button, null)
        labels = button.findViewById(R.id.bundle_up_labels)
        labels.findViewById<TextView>(R.id.bundle_up_label).text = "App"
        labels.findViewById<TextView>(R.id.bundle_up_split_label).text = "split_config.arm64_v8a_extra_resources.apk"
        activity.addContentView(button, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
      }

      withContext(Dispatchers.Main.immediate) {
        withTimeout(15_000) {
          while (!labels.hasWindowFocus() || !labels.isLaidOut || !labels.getGlobalVisibleRect(Rect())) awaitFrame()
          val short = labels.width
          val full = labels.findViewById<TextView>(R.id.bundle_up_split_label).measuredWidth
          assertTrue("The split name should need more space than the owner", full > short)

          labels.setCollapseFraction(1f)
          assertEquals("An immediate measure must still use the short width", short, labels.measureWidth(full))
          var previous = short
          var wideningFrames = 0
          while (wideningFrames < 2 || previous < short + (full - short) / 3) {
            awaitFrame()
            val width = labels.width
            assertTrue("The pill jumped to full width before painting intermediate widths", width < full)
            if (width > previous) wideningFrames++
            previous = width
          }

          val turningWidth = labels.measureWidth(full)
          labels.setCollapseFraction(0f)
          assertEquals("Reversing must preserve the current width", turningWidth, labels.measureWidth(full))
          var sawNarrowingFrame = false
          while (labels.width != short) {
            awaitFrame()
            if (labels.width in (short + 1) until turningWidth) sawNarrowingFrame = true
          }
          assertTrue("The pill should narrow over frames on the way back", sawNarrowingFrame)

          labels.setCollapseFraction(1f)
          while (labels.width != full) awaitFrame()
        }
      }
    }
  }

  private fun BundleUpLabelsView.measureWidth(maxWidth: Int): Int {
    forceLayout()
    measure(
      View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
      View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
    )
    return measuredWidth
  }
}
