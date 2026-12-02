package com.absinthe.libchecker.domain.app.list.ui

import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.ViewTreeObserver
import android.view.Window
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import coil3.BitmapImage
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.request.Options
import coil3.size.Size
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.list.ui.adapter.AppAdapter
import com.absinthe.libchecker.domain.app.list.ui.view.AppItemView
import com.absinthe.libchecker.domain.home.ui.MainActivity
import java.util.Collections
import kotlin.math.ceil
import org.junit.AssumptionViolatedException
import org.junit.Test
import org.junit.runner.RunWith

/** The same observer runs against both implementations. No test hooks in the view or image loader. */
@RunWith(AndroidJUnit4::class)
@LargeTest
class HomeIconScrollTimingTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()

  @Test
  fun measureVisibleIcons() {
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      val list = awaitAppList(scenario)
      val context = list.context
      val loader = SingletonImageLoader.get(context)
      val cache = checkNotNull(loader.memoryCache)
      val side = context.resources.getDimensionPixelSize(R.dimen.app_icon_size)
      val options = Options(context, size = Size(side, side))

      // Compute the display's actual cache keys before measuring, including any activity theme override.
      @Suppress("DEPRECATION")
      val keys = context.packageManager.getInstalledPackages(0).mapNotNull { info ->
        if (info.applicationInfo == null) return@mapNotNull null
        loader.components.key(info, options)?.let { info.packageName to MemoryCache.Key(it) }
      }.toMap()
      lateinit var window: Window
      scenario.onActivity { window = it.window }
      val thread = HandlerThread("HomeIconFrameMetrics").apply { start() }
      val frames = Collections.synchronizedList(mutableListOf<Frame>())
      val listener = Window.OnFrameMetricsAvailableListener { _, frame, dropped ->
        if (frame.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 0L) {
          val total = frame.getMetric(FrameMetrics.TOTAL_DURATION)
          val deadline = if (Build.VERSION.SDK_INT >= 31) frame.getMetric(FrameMetrics.DEADLINE) else -1L
          frames.add(
            Frame(
              frame.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP),
              total,
              if (deadline > 0) total - deadline else null,
              frame.getMetric(FrameMetrics.DRAW_DURATION),
              dropped
            )
          )
        }
      }
      val handler = Handler(thread.looper)
      var pssPeak = 0L
      var sampleCount = 0
      fun memoryCheckpoint(): Long {
        val pss = Debug.getPss()
        pssPeak = maxOf(pssPeak, pss)
        sampleCount++
        return pss
      }
      instrumentation.runOnMainSync {
        list.stopScroll()
        list.scrollToPosition(0)
        window.addOnFrameMetricsAvailableListener(listener, handler)
      }
      try {
        SystemClock.sleep(650)
        cache.clear()
        val initialPss = memoryCheckpoint()
        fun phase(name: String, movement: () -> Unit) {
          lateinit var observer: IconDrawObserver
          var start = 0L
          var end = 0L
          instrumentation.runOnMainSync {
            observer = IconDrawObserver(list, keys)
            observer.seedExistingRows()
            list.viewTreeObserver.addOnDrawListener(observer)
            start = System.nanoTime()
          }
          try {
            movement()
          } finally {
            instrumentation.runOnMainSync {
              end = System.nanoTime()
              list.viewTreeObserver.removeOnDrawListener(observer)
            }
          }
          // Let the RenderThread/HWUI callbacks for the last frames arrive.
          SystemClock.sleep(150)
          val measured = synchronized(frames) { frames.filter { it.vsync in start..end } }
          val overruns = measured.mapNotNull { it.overrun }
          val pss = memoryCheckpoint()
          val rank = observer.report(cache)
          val result = listOf(
            "phase=$name",
            "items=${list.adapter?.itemCount}",
            rank,
            "frames=${measured.size}",
            "frameP95us=${percentileUs(measured.map { it.total }, .95)}",
            "frameP99us=${percentileUs(measured.map { it.total }, .99)}",
            "drawP95us=${percentileUs(measured.map { it.draw }, .95)}",
            "overrunP95us=${percentileUs(overruns, .95)}",
            "overrunP99us=${percentileUs(overruns, .99)}",
            "late=${overruns.count { it > 0 }}",
            "frameReportsDropped=${measured.sumOf { it.dropped }}",
            "cacheBytes=${cache.size}",
            "cacheLimitBytes=${cache.maxSize}",
            "initialPssKiB=$initialPss",
            "pssKiB=$pss",
            "checkpointPeakPssKiB=$pssPeak",
            "pssCheckpoints=$sampleCount"
          ).joinToString(" ")
          instrumentation.sendStatus(0, Bundle().apply { putString("homeIcons", result) })
          println("HOME_ICONS $result")
          if (name != "idle") {
            check(measured.isNotEmpty() && observer.visitCount > 0) { "No measured movement: $result" }
          }
        }
        fun fling(direction: Int, windowMs: Long) {
          instrumentation.runOnMainSync { list.fling(0, direction * list.height * 4) }
          SystemClock.sleep(windowMs)
        }
        fun stop() {
          instrumentation.runOnMainSync { list.stopScroll() }
          SystemClock.sleep(180)
        }
        phase("cold-forward") {
          repeat(3) { fling(1, 300) }
          stop()
        }
        phase("warm-reverse") {
          repeat(3) { fling(-1, 300) }
          stop()
        }
        phase("position-jumps") {
          // Tests the same discontinuity as dragging the fast scroller, not its gesture handling.
          for (percent in listOf(80, 35, 92, 5)) {
            instrumentation.runOnMainSync { list.scrollToPosition((list.adapter!!.itemCount - 1) * percent / 100) }
            SystemClock.sleep(220)
          }
        }
        phase("ten-roundtrips") {
          repeat(10) {
            fling(1, 260)
            fling(-1, 260)
          }
          stop()
        }
        phase("idle") { SystemClock.sleep(750) }
        // This checkpoint is outside every timed gesture. Compare retained memory separately
        // from a transient peak whose value depends on when ART last collected.
        repeat(2) {
          Runtime.getRuntime().gc()
          System.runFinalization()
          SystemClock.sleep(350)
        }
        val memory = Debug.MemoryInfo().also(Debug::getMemoryInfo)
        instrumentation.sendStatus(
          0,
          Bundle().apply {
            putString(
              "homeIconsRetained",
              "pssKiB=${memory.totalPss} javaPssKiB=${memory.dalvikPss} nativePssKiB=${memory.nativePss} " +
                "graphicsKiB=${memory.getMemoryStat("summary.graphics")} cacheBytes=${cache.size}"
            )
          }
        )
      } finally {
        instrumentation.runOnMainSync { window.removeOnFrameMetricsAvailableListener(listener) }
        thread.quitSafely()
      }
    }
  }

  private fun awaitAppList(scenario: ActivityScenario<MainActivity>): RecyclerView {
    val deadline = SystemClock.uptimeMillis() + 30_000L
    var list: RecyclerView? = null
    while (list == null && SystemClock.uptimeMillis() < deadline) {
      scenario.onActivity { activity ->
        val found = activity.findViewById<RecyclerView>(android.R.id.list)
        if (found?.isShown == true && found.adapter is AppAdapter && (found.adapter?.itemCount ?: 0) >= 25 &&
          found.childCount > 0 && found.canScrollVertically(1)
        ) {
          list = found
        }
      }
      if (list == null) SystemClock.sleep(120)
    }
    return list ?: throw AssumptionViolatedException("The timing scenario requires at least 25 visible-list app entries")
  }

  private data class Frame(val vsync: Long, val total: Long, val overrun: Long?, val draw: Long, val dropped: Int)

  private class IconDrawObserver(
    private val list: RecyclerView,
    private val keys: Map<String, MemoryCache.Key>
  ) : ViewTreeObserver.OnDrawListener {
    private val adapter = list.adapter as AppAdapter
    private val clip = Rect()
    private val iconRect = Rect()
    private val active = mutableMapOf<String, Visit>()
    private val visits = mutableListOf<Visit>()
    private var frame = 0
    val visitCount get() = visits.size

    fun seedExistingRows() = sample(0L, seed = true)

    override fun onDraw() = sample(System.nanoTime(), seed = false)

    private fun sample(now: Long, seed: Boolean) {
      frame++
      if (!list.getLocalVisibleRect(clip)) return
      for (index in 0 until list.childCount) {
        val row = list.getChildAt(index) as? AppItemView ?: continue
        val position = list.getChildAdapterPosition(row)
        val pkg = adapter.data.getOrNull(position)?.packageName ?: continue
        // Shadows, dividers and the row's text may enter earlier than the icon.
        val icon = row.container.icon
        icon.getDrawingRect(iconRect)
        list.offsetDescendantRectToMyCoords(icon, iconRect)
        if (!Rect.intersects(iconRect, clip) || !keys.containsKey(pkg)) continue
        val visit = active.getOrPut(pkg) {
          Visit(pkg, now).also { if (!seed) visits.add(it) }
        }
        visit.lastFrame = frame
        if (visit.entered != 0L) {
          val bitmap = (icon.drawable as? BitmapDrawable)?.bitmap
          if (bitmap != null) {
            val id = System.identityHashCode(bitmap)
            if (visit.pictures.lastOrNull()?.identity != id) visit.pictures.add(Picture(id, now))
          }
        }
      }
      val it = active.values.iterator()
      while (it.hasNext()) {
        val visit = it.next()
        if (visit.lastFrame != frame) {
          visit.exited = true
          it.remove()
        }
      }
    }

    fun report(cache: MemoryCache): String {
      // Inspect cache identity after the gesture so this observer never changes its LRU during a draw.
      // Use integer identities, so the observer does not retain bitmaps or inflate the PSS readings.
      val identities = visits.map { it.pkg }.distinct().associateWith { pkg ->
        (cache[keys.getValue(pkg)]?.image as? BitmapImage)?.bitmap?.let(System::identityHashCode)
      }
      val ownerByBitmap = identities.entries.mapNotNull { (pkg, id) -> id?.let { it to pkg } }.toMap()
      val lags = mutableListOf<Long>()
      var exitedPending = 0
      var visiblePending = 0
      var unknown = 0
      var wrong = 0
      for (visit in visits) {
        val expected = identities[visit.pkg]
        if (visit.pictures.any { ownerByBitmap[it.identity]?.let { pkg -> pkg != visit.pkg } == true }) wrong++
        val correct = visit.pictures.firstOrNull { it.identity == expected }
        when {
          correct != null -> lags.add(correct.drawTime - visit.entered)
          visit.pictures.isNotEmpty() -> unknown++
          visit.exited -> exitedPending++
          else -> visiblePending++
        }
      }
      return "visits=${visits.size} firstDraw=${lags.count { it == 0L }} verified=${lags.size} " +
        "iconP50us=${percentileUs(lags, .5)} iconP95us=${percentileUs(lags, .95)} " +
        "exitedPending=$exitedPending visiblePending=$visiblePending unresolvedBitmaps=$unknown wrongVisits=$wrong"
    }
  }

  private data class Picture(val identity: Int, val drawTime: Long)

  private class Visit(val pkg: String, val entered: Long) {
    val pictures = mutableListOf<Picture>()
    var lastFrame = 0
    var exited = false
  }

  private companion object {
    fun percentileUs(values: List<Long>, percentile: Double): Long {
      if (values.isEmpty()) return -1L
      return values.sorted()[ceil(values.size * percentile).toInt() - 1] / 1000L
    }
  }
}
