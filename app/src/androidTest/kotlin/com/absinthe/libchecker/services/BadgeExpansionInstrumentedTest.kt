package com.absinthe.libchecker.services

import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.Picture
import android.graphics.RectF
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.lc.rulesbundle.R as RuleR
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.data.monitor.BadgeExpansion
import com.absinthe.libchecker.data.monitor.ComponentOverlay
import com.absinthe.libchecker.data.monitor.NativeLoad
import com.absinthe.libchecker.domain.home.ui.MainActivity
import com.absinthe.libchecker.domain.rules.AndroidRuleIcon
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.utils.extensions.dp
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BadgeExpansionInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val renderer = BadgeRenderer(context)
  private val rule = RuleInfo("liba.so", NATIVE, "SDK", AndroidRuleIcon(RuleR.drawable.ic_sdk_placeholder, true))
  private val badge = ComponentBadge(
    ComponentName(context.packageName, rule.libName),
    rule,
    NATIVE,
    0,
    others = List(3) { rule },
    earlierLoads = List(3) { NativeLoad(1, 2, 3, 4, context.packageName, "lib${it}example.so") }
  )
  private val width = 280.dp
  private val height = 94.dp

  private fun frame(expansion: BadgeExpansion): Bitmap {
    val bitmap = createBitmap(width, height + 160.dp)
    expansion.draw(Canvas(bitmap), width / 2f, height / 2f, width.toFloat(), height.toFloat(), 1f, 1f, 36.dp.toFloat())
    return bitmap
  }

  @Test
  fun onlyAStationaryButtonTapTogglesTheList() {
    var taps = 0
    var releases = 0
    val view = SwipeView(context, { taps++ }, { _, _ -> }) { _, _, _, _, released -> if (released) releases++ }
    view.layout(0, 0, width, height)
    fun send(action: Int, x: Int) {
      val event = MotionEvent.obtain(1, 10, action, x.toFloat(), (height - 26.dp).toFloat(), 0)
      view.onTouchEvent(event)
      event.recycle()
    }
    val button = width - 32.dp
    send(MotionEvent.ACTION_DOWN, button)
    send(MotionEvent.ACTION_UP, button)
    send(MotionEvent.ACTION_DOWN, 40.dp)
    send(MotionEvent.ACTION_UP, 40.dp)
    send(MotionEvent.ACTION_DOWN, button)
    send(MotionEvent.ACTION_CANCEL, button)
    send(MotionEvent.ACTION_DOWN, button)
    send(MotionEvent.ACTION_MOVE, 40.dp)
    send(MotionEvent.ACTION_UP, button)
    assertEquals(1, taps)
    assertEquals(1, releases)
  }

  @Test
  fun holdingTheArrowSuppressesToggleAndReleasesOnUpOrCancel() {
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      for (finish in listOf(MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL)) {
        val held = CountDownLatch(1)
        val transitions = mutableListOf<Pair<Boolean, Boolean>>()
        lateinit var view: SwipeView
        fun send(action: Int) {
          val event = MotionEvent.obtain(1, 10, action, (width - 32.dp).toFloat(), (height - 26.dp).toFloat(), 0)
          view.onTouchEvent(event)
          event.recycle()
        }
        scenario.onActivity { activity ->
          view = SwipeView(activity, { error("Unexpected toggle") }, { down, confirmed ->
            transitions += down to confirmed
            if (confirmed) held.countDown()
          }) { _, _, _, _, _ -> error("Unexpected drag") }
          view.isHapticFeedbackEnabled = false
          activity.addContentView(view, ViewGroup.LayoutParams(width, height))
          view.layout(0, 0, width, height)
          send(MotionEvent.ACTION_DOWN)
        }
        assertTrue(held.await(ViewConfiguration.getLongPressTimeout() + 3000L, TimeUnit.MILLISECONDS))
        scenario.onActivity {
          send(finish)
          (view.parent as ViewGroup).removeView(view)
          assertEquals(listOf(true to false, true to true, false to true), transitions)
        }
      }
    }
  }

  @Test
  fun groupedChipsAndTimingsKeepTheSingleBadgeRightMargin() = runBlocking {
    val single = badge.copy(others = emptyList(), earlierLoads = emptyList(), durationNs = 1234567L)
    val plain = renderer.render(single, width)
    val grouped = renderer.render(badge.copy(durationNs = single.durationNs), width)
    val row = createBitmap(width, 48.dp)
    val sameFile = badge.copy(earlierLoads = badge.earlierLoads.map { it.copy(name = rule.libName) })
    Canvas(row).drawPicture(renderer.details(sameFile, width) { single.durationNs }.first())
    // Compare geometry, allowing for subpixel text rasterization at different widths.
    fun margin(bitmap: Bitmap, top: Int, range: IntRange): Int {
      val right = (bitmap.width - 1 downTo bitmap.width - 85.dp).first { x ->
        range.any { y -> Color.alpha(bitmap.getPixel(x, top + y)) > 128 }
      }
      return bitmap.width - right - 1
    }
    for (range in listOf(8.dp..23.dp, 30.dp..45.dp)) {
      val expected = margin(plain, 39.dp, range).toFloat()
      assertEquals(expected, margin(grouped, 39.dp, range).toFloat(), 1f)
      assertEquals(expected, margin(row, 0, range).toFloat(), 1f)
    }
  }

  @Test
  fun springRespondsEarlyAndPreservesVelocityWhenReversed() = runBlocking {
    val rows = renderer.details(badge, width) { null }
    val expansion = BadgeExpansion()
    expansion.reset(true)
    expansion.resize(rows, 2)
    expansion.advance(80f)
    assertTrue(expansion.fraction in 0.4f..0.75f)
    val before = expansion.fraction
    expansion.resize(emptyList(), 0)
    assertEquals(before, expansion.fraction, 0f)
    expansion.advance(5f)
    assertTrue(expansion.fraction > before)
    expansion.advance(100f)
    assertTrue(expansion.fraction < before)
    expansion.advance(255f)
    assertFalse(expansion.animating)
    assertEquals(0f, expansion.fraction, 0f)
  }

  @Test
  fun springTravelIsIndependentOfFrameRate() = runBlocking {
    val rows = renderer.details(badge, width) { null }
    fun sample(frames: Int): Float {
      val expansion = BadgeExpansion()
      expansion.reset(true)
      expansion.resize(rows, 2)
      repeat(frames) { expansion.advance(100f / frames) }
      return expansion.fraction
    }
    assertEquals(sample(1), sample(6), 0.0001f)
    assertEquals(sample(6), sample(12), 0.0001f)
  }

  @Test
  fun springKeepsTheBottomLevelAndRestoresTheButton() = runBlocking {
    val rows = renderer.details(badge, width) { null }
    val expansion = BadgeExpansion()
    expansion.reset(true)
    val collapsed = frame(expansion)
    assertEquals(Color.TRANSPARENT, collapsed.getPixel(width - 32.dp, height + 34.dp))
    assertTrue(Color.alpha(collapsed.getPixel(width - 32.dp, height + 2.dp)) > 0)
    expansion.resize(rows, 2)
    expansion.advance(210f)
    fun assertLevelEdge() {
      val path = Path()
      expansion.outline(path, width / 2f, width / 2f, 0f, height.toFloat(), 28.dp.toFloat())
      val bounds = RectF()
      path.computeBounds(bounds, true)
      assertEquals(height + expansion.visibleHeight.toFloat(), bounds.bottom, 0.5f)
      assertTrue(bounds.width() > width)
    }
    assertTrue(expansion.visibleHeight in 80.dp until 96.dp)
    assertLevelEdge()
    expansion.advance(210f)
    assertEquals(2 * 48.dp, expansion.visibleHeight)
    expansion.resize(emptyList(), 0)
    expansion.advance(180f)
    assertTrue(expansion.visibleHeight in 1 until 16.dp)
    assertLevelEdge()
    expansion.advance(180f)
    assertTrue(collapsed.sameAs(frame(expansion)))
    assertFalse(expansion.animating)
  }

  @Test
  fun subtleBorderFollowsTheCardWithoutTintingItsInterior() {
    withOverlay { overlay, _ ->
      val content = createBitmap(width, height)
      val bottom = height + ComponentBadge.BUTTON_SPACE
      val buffer = createBitmap(width, bottom + 100.dp)
      fun checkFrame(edge: Int) {
        buffer.eraseColor(Color.TRANSPARENT)
        overlay.drawDrop(Canvas(buffer), content)
        val top = buffer.getPixel(width / 2, 0)
        assertTrue(Color.red(top) in 24..80)
        assertEquals(Color.red(top), Color.green(top))
        assertEquals(Color.red(top), Color.blue(top))
        assertEquals(top, buffer.getPixel(width / 2, edge - 1))
        assertEquals(Color.BLACK, buffer.getPixel(width / 2, edge - 3.dp))
        assertEquals(Color.TRANSPARENT, buffer.getPixel(width / 2, edge))
        assertEquals(Color.TRANSPARENT, buffer.getPixel(0, 0))
      }
      checkFrame(bottom)
      val rows = List(2) { Picture() }
      assertTrue(overlay.resize(rows, 2, 1, 0f))
      checkFrame(bottom + 2 * 48.dp)
      assertTrue(overlay.resize(emptyList(), 0, 1, 0f))
      checkFrame(bottom)
    }
  }

  @Test
  fun missingTouchHostCannotPinAnExpandedBadge() = runBlocking {
    val rows = renderer.details(badge, width) { null }
    withOverlay { overlay, layer ->
      assertTrue(overlay.hitsButton(0.1f))
      assertFalse(overlay.resize(rows, 2, 0, 1f))
      layer.release()
      assertFalse(overlay.resize(rows, 2, 1, 1f))
    }
  }

  @Test
  fun shortHorizontalSpringDoesNotStealTheNextVerticalScroll() = runBlocking {
    val rows = renderer.details(badge, width) { null }
    withOverlay { overlay, _ ->
      assertTrue(overlay.resize(rows, 2, 1, 0f))
      overlay.drag(1, 24f, 0f, 0f, 0f, false)
      overlay.drag(1, 24f, 0f, 0f, 0f, true)
      overlay.doFrame(System.nanoTime() + 1_000_000_000L)
      assertFalse(overlay.dismissing)
      overlay.drag(1, 0f, -130.dp.toFloat(), 0f, -2000f, true)
      assertFalse(overlay.dismissing)
      overlay.drag(1, 180.dp.toFloat(), 0f, 2000f, 0f, true)
      assertTrue(overlay.dismissing)
    }
  }

  private fun withOverlay(check: (ComponentOverlay, SurfaceControl) -> Unit) {
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      val overlay = ComponentOverlay({ error("Unexpected rendering failure") }, {})
      val layer = SurfaceControl.Builder().setName("Badge input test").setBufferSize(width, height + 36.dp).build()
      try {
        overlay.display(createBitmap(width, height), RectF(), 0, width, 0f, 0, layer, 1, true, 2)
        check(overlay, layer)
      } finally {
        overlay.display(null, null, 0, 0, 0f, 0, null, 2, false, 0)
        if (layer.isValid) layer.release()
      }
    }
  }

  @Test
  fun buttonHitAreaStaysInScreenPixelsThroughoutTheAnimation() = runBlocking {
    val rows = renderer.details(badge, width) { null }
    val expansion = BadgeExpansion()
    expansion.reset(true)
    expansion.resize(rows, 2)
    for (step in listOf(0f, 210f, 210f, 180f, 180f)) {
      if (step == 180f && !expansion.animating) expansion.resize(emptyList(), 0)
      expansion.advance(step)
      val current = height + ComponentBadge.BUTTON_SPACE + expansion.visibleHeight
      assertTrue(expansion.hitsButton(26.dp.toFloat() / current, current))
      assertFalse(expansion.hitsButton(55.dp.toFloat() / current, current))
    }
  }

  @Test
  fun scrollingRevealsEarlierFilesWithoutMovingTheButton() = runBlocking {
    val rows = renderer.details(badge, width) { if (it.name == "lib2example.so") 1234567L else null }
    val expansion = BadgeExpansion()
    expansion.reset(true)
    expansion.resize(rows, 2)
    expansion.advance(Float.MAX_VALUE)
    val top = frame(expansion)
    assertFalse(expansion.scroll(90f, 2f, false))
    assertFalse(expansion.scroll(10f, 25f, true))
    assertTrue(expansion.scroll(0f, -5000f, true))
    val bottom = frame(expansion)
    assertFalse(top.sameAs(bottom))
    fun button(bitmap: Bitmap) = Bitmap.createBitmap(bitmap, width - 46.dp, height + 92.dp, 28.dp, 28.dp)
    assertTrue(button(top).sameAs(button(bottom)))
    assertTrue(expansion.scroll(0f, 5000f, true))
    assertTrue(top.sameAs(frame(expansion)))
  }
}
