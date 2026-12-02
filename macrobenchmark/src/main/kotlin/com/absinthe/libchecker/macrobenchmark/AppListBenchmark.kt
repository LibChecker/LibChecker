package com.absinthe.libchecker.macrobenchmark

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.os.Trace
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@LargeTest
@RunWith(AndroidJUnit4::class)
class AppListBenchmark {

  @get:Rule
  val benchmarkRule = MacrobenchmarkRule()

  @Test
  fun scrollHomeAppList() = benchmarkRule.measureRepeated(
    packageName = TARGET_PACKAGE,
    metrics = listOf(FrameTimingMetric()),
    compilationMode = CompilationMode.None(),
    iterations = 5,
    setupBlock = {
      requireUncontaminatedBenchmarkEnvironment()
      pressHome()
      startActivityAndWait {
        it.flags = Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK
      }
      check(
        device.wait(
          Until.hasObject(By.res(ANDROID_PACKAGE, APP_LIST_RES_ID)),
          UI_TIMEOUT_MS
        )
      ) {
        "App list did not show a RecyclerView"
      }
      check(
        device.wait(
          Until.hasObject(By.pkg(TARGET_PACKAGE).textStartsWith(PACKAGE_NAME_PREFIX)),
          UI_TIMEOUT_MS
        )
      ) {
        "App list did not show a visible package row"
      }
    }
  ) {
    val width = device.displayWidth
    val height = device.displayHeight
    repeat(SCROLL_REPEAT_COUNT) {
      device.swipe(
        width / 2,
        (height * 0.78f).toInt(),
        width / 2,
        (height * 0.32f).toInt(),
        SCROLL_STEPS
      )
      device.waitForIdle()
    }
    check(
      device.wait(
        Until.hasObject(By.pkg(TARGET_PACKAGE).textStartsWith(PACKAGE_NAME_PREFIX)),
        UI_TIMEOUT_MS
      )
    ) {
      "App list did not keep visible package rows after scrolling"
    }
  }

  @Test
  fun flingAndJumpHomeAppList() {
    if (InstrumentationRegistry.getArguments().getString("homeGestureOnly").toBoolean()) {
      // Run the same journey once when an external Perfetto session owns the trace.
      MacrobenchmarkScope(TARGET_PACKAGE, true).apply {
        performHomeGestures(openHomeList())
      }
      return
    }
    lateinit var list: AccessibilityNodeInfo
    benchmarkRule.measureRepeated(
      packageName = TARGET_PACKAGE,
      metrics = listOf(FrameTimingMetric()),
      compilationMode = CompilationMode.None(),
      iterations = 5,
      setupBlock = { list = openHomeList() },
      measureBlock = { performHomeGestures(list) }
    )
  }

  private fun MacrobenchmarkScope.openHomeList(): AccessibilityNodeInfo {
    requireUncontaminatedBenchmarkEnvironment()
    pressHome()
    startActivityAndWait {
      it.flags = Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK
    }
    check(device.wait(Until.hasObject(By.pkg(TARGET_PACKAGE).textStartsWith(PACKAGE_NAME_PREFIX)), UI_TIMEOUT_MS)) {
      "Home did not show package rows"
    }
    return checkNotNull(device.findObject(By.res(ANDROID_PACKAGE, APP_LIST_RES_ID))).accessibilityNodeInfo
  }

  private fun MacrobenchmarkScope.performHomeGestures(list: AccessibilityNodeInfo) {
    val bounds = Rect().also(list::getBoundsInScreen)
    val upper = bounds.top + bounds.height() * 3 / 10
    val lower = bounds.top + bounds.height() * 8 / 10
    val x = bounds.centerX()
    traceGesture("homeFlingForward") {
      repeat(3) {
        check(device.swipe(x, lower, x, upper, 7))
        SystemClock.sleep(120)
      }
    }
    traceGesture("homeFlingReverse") {
      repeat(2) {
        check(device.swipe(x, upper, x, lower, 7))
        SystemClock.sleep(120)
      }
    }
    val before = list.firstVisibleRow()
    val count = checkNotNull(list.collectionInfo).rowCount
    check(count > 0 && before >= 0) { "Cannot read row positions before fast scrolling" }
    val resources = InstrumentationRegistry.getInstrumentation().context.resources
    // The MD2 track has a 48dp hit area. Stay inside it and away from the back-gesture edge.
    val inset = (32 * resources.displayMetrics.density).toInt()
    val edgeX = if (resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) bounds.left + inset else bounds.right - inset
    val towardsEnd = before < count / 2
    val start = bounds.top + bounds.height() * (if (towardsEnd) 25 else 75) / 100
    val end = bounds.top + bounds.height() * (if (towardsEnd) 85 else 15) / 100
    traceGesture("homeFastScrollbar") {
      check(device.swipe(edgeX, start, edgeX, end, 16))
      SystemClock.sleep(150)
    }
    val after = list.firstVisibleRow()
    val distance = if (towardsEnd) after - before else before - after
    // A normal swipe moves rows in the opposite direction to a scrollbar drag.
    check(after >= 0 && distance >= maxOf(1, count / 5)) {
      "Fast scrollbar did not jump across the list: first row $before -> $after of $count"
    }
  }

  private fun AccessibilityNodeInfo.firstVisibleRow(): Int {
    check(refresh()) { "Home RecyclerView disappeared during the gesture" }
    for (index in 0 until childCount) {
      val child = getChild(index) ?: continue
      val row = child.collectionItemInfo?.rowIndex
      if (row != null && row >= 0 && child.isVisibleToUser) return row
    }
    return -1
  }

  private inline fun traceGesture(name: String, block: () -> Unit) {
    Trace.beginSection(name)
    try {
      block()
    } finally {
      Trace.endSection()
    }
  }

  @Test
  fun searchGooglePlayServices() = benchmarkRule.measureRepeated(
    packageName = TARGET_PACKAGE,
    metrics = listOf(FrameTimingMetric()),
    compilationMode = CompilationMode.None(),
    iterations = 5,
    setupBlock = {
      pressHome()
      startActivityAndWait {
        it.flags = Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK
      }
      check(
        device.wait(
          Until.hasObject(By.res(TARGET_PACKAGE, SEARCH_MENU_RES_ID)),
          UI_TIMEOUT_MS
        )
      ) {
        "App list did not show the search action"
      }
    }
  ) {
    val searchAction = device.wait(
      Until.findObject(By.res(TARGET_PACKAGE, SEARCH_MENU_RES_ID)),
      UI_TIMEOUT_MS
    ) ?: error("Could not find the search action")
    searchAction.click()

    val searchField = device.wait(
      Until.findObject(By.res(TARGET_PACKAGE, SEARCH_TEXT_RES_ID)),
      UI_TIMEOUT_MS
    ) ?: error("Could not find the search text field")
    searchField.setText(GOOGLE_PLAY_SERVICES_QUERY)

    check(
      device.wait(
        Until.hasObject(By.pkg(TARGET_PACKAGE).text(GOOGLE_PLAY_SERVICES_PACKAGE)),
        UI_TIMEOUT_MS
      )
    ) {
      "Search results did not show $GOOGLE_PLAY_SERVICES_PACKAGE"
    }
  }

  @Test
  fun returnFromFilteredAppDetailKeepsFilteredList() = benchmarkRule.measureRepeated(
    packageName = TARGET_PACKAGE,
    metrics = listOf(FrameTimingMetric()),
    compilationMode = CompilationMode.None(),
    iterations = 1,
    setupBlock = {
      pressHome()
      startActivityAndWait {
        it.flags = Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK
      }
      check(
        device.wait(
          Until.hasObject(By.res(TARGET_PACKAGE, SEARCH_MENU_RES_ID)),
          UI_TIMEOUT_MS
        )
      ) {
        "App list did not show the search action"
      }
    }
  ) {
    val searchAction = device.wait(
      Until.findObject(By.res(TARGET_PACKAGE, SEARCH_MENU_RES_ID)),
      UI_TIMEOUT_MS
    ) ?: error("Could not find the search action")
    searchAction.click()

    val searchField = device.wait(
      Until.findObject(By.res(TARGET_PACKAGE, SEARCH_TEXT_RES_ID)),
      UI_TIMEOUT_MS
    ) ?: error("Could not find the search text field")
    searchField.setText(GOOGLE_PLAY_SERVICES_QUERY)

    val result = device.wait(
      Until.findObject(By.pkg(TARGET_PACKAGE).text(GOOGLE_PLAY_SERVICES_PACKAGE)),
      UI_TIMEOUT_MS
    ) ?: error("Search results did not show $GOOGLE_PLAY_SERVICES_PACKAGE")
    device.waitForIdle()
    val filteredPackages = device.findObjects(
      By.pkg(TARGET_PACKAGE).textStartsWith(PACKAGE_NAME_PREFIX)
    ).mapNotNullTo(linkedSetOf()) { it.text }
    result.click()
    check(
      device.wait(
        Until.hasObject(By.res(TARGET_PACKAGE, APP_DETAIL_TAB_LAYOUT_RES_ID)),
        UI_TIMEOUT_MS
      )
    ) {
      "App detail page did not open"
    }

    device.pressBack()
    val deadline = SystemClock.uptimeMillis() + RETURN_OBSERVATION_MS
    val unexpectedPackages = linkedSetOf<String>()
    while (SystemClock.uptimeMillis() < deadline) {
      device.findObjects(By.pkg(TARGET_PACKAGE).textStartsWith(PACKAGE_NAME_PREFIX))
        .mapNotNullTo(unexpectedPackages) { it.text }
      unexpectedPackages.removeAll(filteredPackages)
    }

    check(unexpectedPackages.isEmpty()) {
      "Returning from detail briefly showed unfiltered packages: $unexpectedPackages"
    }
    check(
      device.wait(
        Until.hasObject(By.pkg(TARGET_PACKAGE).text(GOOGLE_PLAY_SERVICES_PACKAGE)),
        UI_TIMEOUT_MS
      )
    ) {
      "Filtered result was not restored after returning from detail"
    }
  }

  private companion object {
    private const val TARGET_PACKAGE = "com.absinthe.libchecker.debug"
    private const val ANDROID_PACKAGE = "android"
    private const val APP_LIST_RES_ID = "list"
    private const val SEARCH_MENU_RES_ID = "search"
    private const val SEARCH_TEXT_RES_ID = "search_src_text"
    private const val APP_DETAIL_TAB_LAYOUT_RES_ID = "tab_layout"
    private const val PACKAGE_NAME_PREFIX = "com."
    private const val GOOGLE_PLAY_SERVICES_PACKAGE = "com.google.android.gms"
    private const val GOOGLE_PLAY_SERVICES_QUERY = "gms"
    private const val UI_TIMEOUT_MS = 15_000L
    private const val RETURN_OBSERVATION_MS = 1_000L
    private const val SCROLL_REPEAT_COUNT = 4
    private const val SCROLL_STEPS = 24
  }
}
