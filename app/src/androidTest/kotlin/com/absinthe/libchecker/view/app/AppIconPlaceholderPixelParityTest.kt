package com.absinthe.libchecker.view.app

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.PixelCopy
import android.widget.FrameLayout
import androidx.appcompat.widget.AppCompatImageView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.list.ui.view.AppItemView
import com.absinthe.libchecker.domain.snapshot.track.ui.TrackActivity
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class AppIconPlaceholderPixelParityTest {
  @Test
  fun rowsDrawIndependentlyAndMatchTheResourceAtTheSameWindowPosition() {
    val mismatches = mutableListOf<String>()
    ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
      var nativeDpi = 0
      scenario.onActivity { nativeDpi = it.resources.configuration.densityDpi }
      for (dpi in setOf(nativeDpi, 160, 420)) {
        for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
          val background = if (night == Configuration.UI_MODE_NIGHT_YES) Color.BLACK else Color.WHITE
          lateinit var backing: FrameLayout
          lateinit var icon: AppCompatImageView
          lateinit var reference: Drawable
          lateinit var candidate: DrawableWrapper
          scenario.onActivity { activity ->
            val config = Configuration(activity.resources.configuration).apply {
              densityDpi = dpi
              uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
            }
            val context = ContextThemeWrapper(activity.createConfigurationContext(config), R.style.AppTheme)
            val style = AppItemView.Style.create(context)
            val row = AppItemView.AppItemContainerView(context, style)
            val second = AppItemView.AppItemContainerView(context, style)
            reference = requireNotNull(AppIconPlaceholder.newDrawable(context))
            assertTrue("dpi=$dpi night=$night row uses ${row.icon.drawable}", row.icon.drawable is DrawableWrapper)
            candidate = row.icon.drawable as DrawableWrapper
            val other = second.icon.drawable as DrawableWrapper
            assertNotSame(candidate, other)
            val tintedReference = requireNotNull(AppIconPlaceholder.newDrawable(context)).mutate()
            verifyRowEffects(tintedReference, other, style.iconSize)
            assertEquals(255, candidate.alpha)

            icon = row.icon
            row.removeView(icon)
            backing = FrameLayout(context).apply {
              setBackgroundColor(background)
              addView(icon, style.iconSize, style.iconSize)
            }
            activity.findViewById<FrameLayout>(android.R.id.content).addView(
              backing,
              FrameLayout.LayoutParams(style.iconSize, style.iconSize, Gravity.CENTER)
            )
          }

          val before = capture(scenario, icon, reference)
          val after = capture(scenario, icon, candidate)
          assertEquals(before.rect, after.rect)
          compare(before.software, after.software, Color.TRANSPARENT, "dpi=$dpi night=$night software", mismatches)
          compare(before.window, after.window, background, "dpi=$dpi night=$night window", mismatches)
          scenario.onActivity { activity ->
            assertTrue("The shared draw should leave the row's private buffer unused", candidate.drawable!!.bounds.isEmpty)
            activity.findViewById<FrameLayout>(android.R.id.content).removeView(backing)
          }
        }
      }
    }
    assertTrue(mismatches.joinToString("\n"), mismatches.isEmpty())
  }

  private fun verifyRowEffects(reference: Drawable, candidate: Drawable, size: Int) {
    fun render(drawable: Drawable) = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
      drawable.setBounds(0, 0, size, size)
      drawable.alpha = 108
      drawable.setTint(Color.MAGENTA)
      drawable.draw(Canvas(it))
    }
    val before = render(reference)
    val after = render(candidate)
    assertTrue("Row alpha/tint differs from the original", before.sameAs(after))
    before.recycle()
    after.recycle()
  }

  private data class Capture(val software: Bitmap, val window: Bitmap, val rect: Rect)

  private fun capture(
    scenario: ActivityScenario<TrackActivity>,
    icon: AppCompatImageView,
    drawable: Drawable
  ): Capture {
    val frame = CountDownLatch(1)
    scenario.onActivity {
      icon.viewTreeObserver.registerFrameCommitCallback { frame.countDown() }
      icon.setImageDrawable(drawable)
      icon.invalidate()
    }
    assertTrue("Frame commit timed out", frame.await(5, TimeUnit.SECONDS))
    val result = ArrayBlockingQueue<Int>(1)
    lateinit var capture: Capture
    scenario.onActivity { activity ->
      assertTrue(icon.isHardwareAccelerated)
      assertTrue(icon.width > 0 && icon.height > 0)
      val software = Bitmap.createBitmap(icon.resources.displayMetrics, icon.width, icon.height, Bitmap.Config.ARGB_8888)
      icon.draw(Canvas(software))
      val window = Bitmap.createBitmap(icon.width, icon.height, Bitmap.Config.ARGB_8888)
      val xy = IntArray(2).also(icon::getLocationInWindow)
      val rect = Rect(xy[0], xy[1], xy[0] + icon.width, xy[1] + icon.height)
      PixelCopy.request(activity.window, rect, window, { result.add(it) }, Handler(Looper.getMainLooper()))
      capture = Capture(software, window, rect)
    }
    assertEquals(PixelCopy.SUCCESS, result.poll(5, TimeUnit.SECONDS))
    return capture
  }

  private fun compare(old: Bitmap, new: Bitmap, backing: Int, label: String, mismatches: MutableList<String>) {
    var covered = 0
    var changed = 0
    var maxDelta = 0
    for (y in 0 until old.height) {
      for (x in 0 until old.width) {
        val a = old.getPixel(x, y)
        val b = new.getPixel(x, y)
        if (a != backing) covered++
        if (a == b) continue
        changed++
        for (shift in 0..24 step 8) {
          maxDelta = maxOf(maxDelta, abs(((a ushr shift) and 255) - ((b ushr shift) and 255)))
        }
      }
    }
    assertTrue("$label missed actual content", covered > old.width * old.height / 4)
    if (changed > 0) mismatches += "$label: $changed/${old.width * old.height} pixels differ, max channel delta=$maxDelta"
    old.recycle()
    new.recycle()
  }
}
