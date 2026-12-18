package com.absinthe.libchecker.domain.statistics.reference.ui.view

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.customview.widget.ExploreByTouchHelper
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.domain.snapshot.track.ui.TrackActivity
import com.absinthe.libchecker.domain.statistics.reference.model.LibReference
import com.absinthe.libchecker.utils.OsUtils
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TreemapPreviewClipInstrumentedTest {
  @Test
  fun denseReflowDoesNotAllocateALayerForEveryThinTile() {
    ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
      scenario.onActivity { activity ->
        val view = LibReferenceTreemapView(activity)
        activity.setContentView(view)
        val density = activity.resources.displayMetrics.density
        val width = (360 * density).toInt()
        val height = width / 2
        val apps = (1..6).map { "pkg$it" }.toSet()
        view.layout(0, 0, width, height * 2)
        view.submitReferences((1..320).map { LibReference("lib$it", null, apps, NATIVE) })
        view.layout(0, 0, width, height)
        view.reflowForViewport()
        val field = LibReferenceTreemapView::class.java.getDeclaredField("filterAnimator").apply { isAccessible = true }
        val animator = field.get(view) as ValueAnimator
        animator.pause()
        animator.currentPlayTime = 30L
        // Count requests on the hardware path, not wall time on the test device.
        var layers = 0
        var thinTiles = 0
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        view.draw(object : Canvas(bitmap) {
          override fun isHardwareAccelerated() = true

          override fun saveLayerAlpha(bounds: RectF?, alpha: Int): Int {
            layers++
            return save()
          }

          override fun drawRoundRect(rect: RectF, rx: Float, ry: Float, paint: Paint) {
            if (rect.width() <= rx * 2 || rect.height() <= ry * 2) thinTiles++
          }
        })
        bitmap.recycle()
        animator.end()
        assertTrue("Expected a dense frame, got $thinTiles thin tiles", thinTiles > 160)
        assertTrue("Expected edge isolation but not a layer per tile: $layers", layers in 1 until thinTiles / 2)
      }
    }
  }

  @Test
  fun hardwarePreviewMatchesGlobalOutlineClip() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    fun field(name: String) = LibReferenceTreemapView::class.java.getDeclaredField(name).apply { isAccessible = true }
    val update = LibReferenceTreemapView::class.java.getDeclaredMethod("updateZoomPreview").apply { isAccessible = true }
    val settle = LibReferenceTreemapView::class.java.getDeclaredMethod("settleZoom", Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
    ActivityScenario.launch(TrackActivity::class.java).use { scenario ->
      lateinit var activity: TrackActivity
      lateinit var view: LibReferenceTreemapView
      lateinit var container: FrameLayout
      var globalClip = false
      scenario.onActivity {
        activity = it
        view = LibReferenceTreemapView(it).apply { isFocusableInTouchMode = true }
        container = object : FrameLayout(it) {
          override fun dispatchDraw(canvas: Canvas) {
            val saved = canvas.save()
            if (globalClip) canvas.clipPath(field("outerPath").get(view) as Path)
            // Record both paths in one RenderNode so the reference does not add a parent clip mask.
            view.draw(canvas)
            canvas.restoreToCount(saved)
          }
        }
        container.setBackgroundColor(Color.WHITE)
        container.addView(view)
        it.setContentView(container)
      }
      instrumentation.waitForIdleSync()
      for ((width, height, padding) in listOf(Triple(600, 900, 12), Triple(180, 320, 0), Triple(800, 480, 20))) {
        scenario.onActivity {
          view.layoutParams = FrameLayout.LayoutParams(width, height)
          view.setPadding(padding, padding, padding, padding)
        }
        instrumentation.waitForIdleSync()
        scenario.onActivity {
          assertEquals(width, view.width)
          assertEquals(height, view.height)
          view.submitReferences((1..80).map { LibReference("Library $it", null, (1..(it + 5)).map { n -> "pkg$n" }.toSet(), NATIVE) })
          field("zoomFocusX").setFloat(view, width * 0.65f)
          field("zoomFocusY").setFloat(view, height * 0.65f)
          assertTrue(view.isHardwareAccelerated)
        }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val pixels = List(2) { IntArray(width * height) }
        fun compareFrame(phase: String) {
          for (index in 0..1) {
            val rect = Rect()
            val committed = CountDownLatch(1)
            scenario.onActivity {
              globalClip = index == 1
              if (OsUtils.atLeastQ()) {
                container.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
              } else {
                container.postOnAnimation { container.postOnAnimation { committed.countDown() } }
              }
              container.invalidate()
              view.invalidate()
              val location = IntArray(2)
              view.getLocationInWindow(location)
              rect.set(location[0], location[1], location[0] + width, location[1] + height)
            }
            assertTrue("Frame not committed: $phase", committed.await(5, TimeUnit.SECONDS))
            val copied = CountDownLatch(1)
            var status = -1
            PixelCopy.request(activity.window, rect, bitmap, {
              status = it
              copied.countDown()
            }, Handler(Looper.getMainLooper()))
            assertTrue(copied.await(5, TimeUnit.SECONDS))
            assertEquals(PixelCopy.SUCCESS, status)
            bitmap.getPixels(pixels[index], 0, width, 0, 0, width, height)
          }
          assertTrue("Empty capture: $phase", pixels[0].any { it != Color.WHITE })
          var maxError = 0
          for (index in pixels[0].indices) {
            for (shift in 0..24 step 8) {
              maxError = maxOf(maxError, abs((pixels[0][index] ushr shift and 255) - (pixels[1][index] ushr shift and 255)))
            }
          }
          assertTrue("$width x $height $phase max channel error=$maxError", maxError <= 2)
        }
        try {
          for (zoom in listOf(1.5f, 0.6f)) {
            scenario.onActivity {
              field("zoom").setFloat(view, zoom)
              update.invoke(view)
              assertTrue(field("previewCells").get(view) != null)
            }
            for (progress in listOf(0f, 0.25f, 0.75f, 1f)) {
              scenario.onActivity {
                field("previewProgress").setFloat(view, progress)
                field("textTransitionProgress").setFloat(view, progress)
                field("animatedCell").setInt(view, 10)
                field("pressScale").setFloat(view, 0.96f)
                val accessibility = field("accessibility").get(view) as ExploreByTouchHelper
                accessibility.requestKeyboardFocusForVirtualView(0)
                assertEquals(0, accessibility.keyboardFocusedVirtualViewId)
                view.accessibilityNodeProvider!!.performAction(0, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
              }
              compareFrame("zoom=$zoom progress=$progress")
            }
            scenario.onActivity {
              settle.invoke(view, false, true)
              (field("zoomAnimator").get(view) as ValueAnimator).end()
            }
          }

          // Exercise the height-only path, followed by the final reflow and a filter
          // with both retained (opaque) and disappearing (translucent) tiles.
          val references = (1..284).map { index ->
            LibReference("Library $index", null, (1..(index % 80 + 1)).map { "pkg$it" }.toSet(), NATIVE)
          }
          scenario.onActivity { view.submitReferences(references) }
          compareFrame("full")
          scenario.onActivity {
            view.layout(0, 0, width, height / 2)
            (field("contentFadeAnimator").get(view) as? ValueAnimator)?.end()
          }
          compareFrame("short")
          val animator = field("filterAnimator")
          for (phase in listOf("reflow", "filter")) {
            scenario.onActivity {
              if (phase == "reflow") {
                view.reflowForViewport()
              } else {
                view.submitReferences(references.take(references.size / 2), animate = true)
              }
              (animator.get(view) as ValueAnimator).pause()
            }
            for (time in listOf(30L, 90L, 165L, 230L)) {
              scenario.onActivity { (animator.get(view) as ValueAnimator).currentPlayTime = time }
              compareFrame("$phase at $time ms")
            }
            scenario.onActivity { (animator.get(view) as ValueAnimator).end() }
          }
        } finally {
          bitmap.recycle()
        }
      }
    }
  }
}
