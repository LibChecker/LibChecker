package com.absinthe.libchecker.domain.settings.ui

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.preference.TwoStatePreference
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.home.ui.MainActivity
import com.absinthe.libchecker.domain.settings.repository.AppearanceSettingsRepository
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.view.app.BlurCoordinatorLayout
import com.absinthe.libchecker.view.app.FLOATING_NAV_CORNER_SMOOTHING
import com.absinthe.libchecker.view.app.FloatingNavigationBar
import com.absinthe.libchecker.view.drawable.setG2Shape
import com.google.android.material.R as MaterialR
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.navigation.NavigationBarView
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class FloatingNavigationPreferenceInstrumentedTest {
  private val appearanceSettings: AppearanceSettingsRepository get() = GlobalContext.get().get()

  @Test
  fun componentMonitorEntryAndServiceRequireAndroid10() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val supported = OsUtils.atLeastQ()
    val service = ComponentName(context, "com.absinthe.libchecker.services.ComponentMonitorService")
    val info = context.packageManager.getServiceInfo(service, PackageManager.MATCH_DISABLED_COMPONENTS)
    assertEquals(supported, info.enabled)
    assertEquals(context.packageName + ":monitor", info.processName)
    val intent = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_APPLICATION_PREFERENCES)
    ActivityScenario.launch<MainActivity>(intent).use { scenario ->
      scenario.onActivity { activity ->
        val settings = requireNotNull(activity.settingsFragment())
        val toggle = requireNotNull(settings.findPreference<TwoStatePreference>("componentMonitor"))
        assertEquals(supported, toggle.isVisible)
        assertEquals(supported, toggle.onPreferenceChangeListener != null)
      }
    }
  }

  @Test
  fun settingsIsCreatedOnDemandAndVisibleOnFirstSelection() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
    var activity: MainActivity? = null
    try {
      instrumentation.targetContext.startActivity(
        Intent(instrumentation.targetContext, MainActivity::class.java)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
      )
      val host = instrumentation.waitForMonitorWithTimeout(monitor, 10_000L) as MainActivity
      activity = host
      assertTrue(
        waitUntil(instrumentation) {
          host.findViewById<NavigationBarView>(R.id.nav_view).isLaidOut
        }
      )
      instrumentation.waitForIdleSync()
      instrumentation.runOnMainSync {
        assertTrue(host.settingsFragment() == null)
        val nav = host.findViewById<NavigationBarView>(R.id.nav_view)
        assertEquals(R.id.navigation_app_list, nav.selectedItemId)
        nav.selectedItemId = R.id.navigation_settings
      }
      assertTrue(
        waitUntil(instrumentation) {
          val settings = host.settingsFragment()
          settings?.isResumed == true &&
            settings.listView.findViewHolderForAdapterPosition(1)?.itemView?.getGlobalVisibleRect(Rect()) == true
        }
      )
      instrumentation.runOnMainSync {
        val settings = requireNotNull(host.settingsFragment())
        val settingsView = settings.requireView()
        val visibleBounds = Rect()
        assertTrue(settingsView.getGlobalVisibleRect(visibleBounds))
        assertTrue(visibleBounds.width() > 0 && visibleBounds.height() > 0)
        val firstRow = settings.listView.findViewHolderForAdapterPosition(1)!!.itemView
        assertEquals(host.getString(R.string.apk_analytics), firstRow.findViewById<TextView>(android.R.id.title).text)
      }
    } finally {
      instrumentation.runOnMainSync { activity?.finish() }
      instrumentation.removeMonitor(monitor)
    }
  }

  @Test
  fun floatingBottomNavigationHasSemicircularEnds() {
    val path = Path().apply {
      setG2Shape(0f, 0f, 320f, 64f, 32f, cornerSmoothing = FLOATING_NAV_CORNER_SMOOTHING)
    }
    // PathMeasure uses a platform-dependent flattening tolerance. Sample both caps explicitly.
    val points = path.approximate(0.01f)
    var perimeter = 0.0
    for (i in points.indices step 3) {
      val x = points[i + 1]
      val y = points[i + 2]
      val centerX = x.coerceIn(32f, 288f)
      assertEquals(32f, hypot(x - centerX, y - 32f), 0.2f)
      if (i > 0) perimeter += hypot(x - points[i - 2], y - points[i - 1])
    }
    assertEquals(512 + Math.PI * 64, perimeter, 0.2)
  }

  @Test
  fun bottomNavigationDisableEndsAtItsNativeMeasuredHeight() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.runOnMainSync {
      val context = androidx.appcompat.view.ContextThemeWrapper(instrumentation.targetContext, R.style.AppTheme)
      val nav = com.absinthe.libchecker.view.app.FloatingBottomNavigationView(context)
      nav.inflateMenu(R.menu.bottom_nav_menu)
      nav.labelVisibilityMode = NavigationBarView.LABEL_VISIBILITY_LABELED
      val density = context.resources.displayMetrics.density
      val widthSpec = View.MeasureSpec.makeMeasureSpec((400 * density).toInt(), View.MeasureSpec.EXACTLY)
      val heightSpec = View.MeasureSpec.makeMeasureSpec((200 * density).toInt(), View.MeasureSpec.AT_MOST)
      for (bottomInset in listOf(0, (24 * density).toInt())) {
        nav.setPadding(0, 0, 0, bottomInset)
        nav.setFloatingProgress(0f)
        nav.measure(widthSpec, heightSpec)
        val attachedHeight = nav.measuredHeight
        for (progress in listOf(1f, 0.001f, 0f, 0.001f, 0f)) {
          nav.setFloatingProgress(progress)
          nav.forceLayout()
          nav.measure(widthSpec, heightSpec)
          if (progress == 1f) {
            assertEquals((64 * density).toInt() + bottomInset, nav.measuredHeight)
          } else {
            assertTrue("Height jumped at the attached endpoint", kotlin.math.abs(nav.measuredHeight - attachedHeight) <= 1)
          }
        }
      }
    }
  }

  @Test
  fun pressingAnotherTabMovesAndShrinksBeforeReleaseAndCancelRestoresSelection() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
    val originalFloatingNavigation = appearanceSettings.isFloatingNavBar
    var activity: MainActivity? = null
    try {
      assertTrue(instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0))
      appearanceSettings.isFloatingNavBar = true
      instrumentation.targetContext.startActivity(
        Intent(instrumentation.targetContext, MainActivity::class.java)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
      )
      val launchedActivity = instrumentation.waitForMonitorWithTimeout(monitor, 10_000L) as MainActivity
      activity = launchedActivity
      val navView = launchedActivity.findViewById<NavigationBarView>(R.id.nav_view)
      assertTrue(waitUntil(instrumentation) { navView.isLaidOut && (navView as FloatingNavigationBar).currentFloatingProgress == 1f })
      val thumb = navView.getChildAt(0)
      var originalSelection = 0
      var originalTranslation = 0f
      val target = Rect()
      val downTime = SystemClock.uptimeMillis()
      fun sendTouch(action: Int, y: Float = target.exactCenterY()) {
        instrumentation.runOnMainSync {
          val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, target.exactCenterX(), y, 0)
          navView.dispatchTouchEvent(event)
          event.recycle()
        }
      }
      instrumentation.runOnMainSync {
        originalSelection = navView.selectedItemId
        originalTranslation = thumb.translationX
        val item = navView.findViewById<View>(R.id.navigation_settings)
        target.set(0, 0, item.width, item.height)
        navView.offsetDescendantRectToMyCoords(item, target)
      }
      sendTouch(MotionEvent.ACTION_DOWN)
      assertTrue(waitUntil(instrumentation) { thumb.translationX > originalTranslation + 20f && thumb.scaleX < 0.99f })
      instrumentation.runOnMainSync { assertEquals(originalSelection, navView.selectedItemId) }
      sendTouch(MotionEvent.ACTION_CANCEL)
      assertTrue(waitUntil(instrumentation) { kotlin.math.abs(thumb.translationX - originalTranslation) < 1f && kotlin.math.abs(thumb.scaleX - 1f) < 0.01f })
      // Sliding out vertically cancels the item's click, but the bar still receives UP.
      sendTouch(MotionEvent.ACTION_DOWN)
      assertTrue(waitUntil(instrumentation) { thumb.translationX > originalTranslation + 20f })
      sendTouch(MotionEvent.ACTION_MOVE, -navView.height.toFloat())
      sendTouch(MotionEvent.ACTION_UP, -navView.height.toFloat())
      assertTrue(
        "Releasing outside a tab left its preview selected",
        waitUntil(instrumentation) {
          navView.selectedItemId == originalSelection && kotlin.math.abs(thumb.translationX - originalTranslation) < 1f && kotlin.math.abs(thumb.scaleX - 1f) < 0.01f
        }
      )
      sendTouch(MotionEvent.ACTION_DOWN)
      assertTrue(waitUntil(instrumentation) { thumb.translationX > originalTranslation + 20f })
      instrumentation.runOnMainSync { (navView as FloatingNavigationBar).setSelectedIndex(0) }
      assertTrue(
        "The current page must override an in-flight preview for another tab",
        waitUntil(instrumentation) { kotlin.math.abs(thumb.translationX - originalTranslation) < 1f }
      )
      sendTouch(MotionEvent.ACTION_CANCEL)
      sendTouch(MotionEvent.ACTION_DOWN)
      sendTouch(MotionEvent.ACTION_UP)
      assertTrue(waitUntil(instrumentation) { navView.selectedItemId == R.id.navigation_settings && thumb.translationX > originalTranslation + 20f && kotlin.math.abs(thumb.scaleX - 1f) < 0.01f })
    } finally {
      instrumentation.runOnMainSync { activity?.finish() }
      appearanceSettings.isFloatingNavBar = originalFloatingNavigation
      instrumentation.removeMonitor(monitor)
      instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }
  }

  @Test
  fun attachedGeometryMatchesSelectedSettingsIndicator() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
    val originalFloatingNavigation = appearanceSettings.isFloatingNavBar
    var activity: MainActivity? = null
    try {
      assertTrue(instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0))
      appearanceSettings.isFloatingNavBar = false
      instrumentation.targetContext.startActivity(
        Intent(instrumentation.targetContext, MainActivity::class.java)
          .setAction(Intent.ACTION_APPLICATION_PREFERENCES)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
      )
      val launchedActivity = instrumentation.waitForMonitorWithTimeout(monitor, 10_000L) as MainActivity
      activity = launchedActivity
      val navView = launchedActivity.findViewById<NavigationBarView>(R.id.nav_view)
      assertTrue(
        waitUntil(instrumentation) {
          navView.isLaidOut && navView.selectedItemId == R.id.navigation_settings &&
            navView.nativeIndicatorReady(navView.selectedItemId) &&
            (navView as FloatingNavigationBar).currentFloatingProgress == 0f
        }
      )

      var selectedTop = Float.NaN
      instrumentation.runOnMainSync {
        selectedTop = navView.nativeIndicatorTop(navView.selectedItemId)
        launchedActivity.setFloatingNavBarEnabled(true)
      }
      assertTrue(
        waitUntil(instrumentation) {
          (navView as FloatingNavigationBar).currentFloatingProgress == 1f
        }
      )
      var capturedTop = Float.NaN
      instrumentation.runOnMainSync {
        capturedTop = navView.capturedNormalIndicatorTop()
      }
      assertEquals("Captured geometry did not use the selected indicator", selectedTop, capturedTop, 1f)
    } finally {
      instrumentation.runOnMainSync { activity?.finish() }
      appearanceSettings.isFloatingNavBar = originalFloatingNavigation
      instrumentation.removeMonitor(monitor)
      instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }
  }

  @Test
  fun persistedFloatingNavigationCapturesAttachedIndicatorBeforeFirstDisable() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
    val originalFloatingNavigation = appearanceSettings.isFloatingNavBar
    var activity: MainActivity? = null
    try {
      assertTrue(instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0))
      appearanceSettings.isFloatingNavBar = true
      instrumentation.targetContext.startActivity(
        Intent(instrumentation.targetContext, MainActivity::class.java)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
      )
      val launchedActivity = instrumentation.waitForMonitorWithTimeout(monitor, 10_000L) as MainActivity
      activity = launchedActivity
      val navView = launchedActivity.findViewById<NavigationBarView>(R.id.nav_view)
      assertTrue(
        waitUntil(instrumentation) {
          navView.isLaidOut && (navView as FloatingNavigationBar).currentFloatingProgress == 1f
        }
      )

      var capturedTop = Float.NaN
      instrumentation.runOnMainSync { capturedTop = navView.capturedNormalIndicatorTop() }
      assertTrue("Attached indicator geometry was not captured before entering floating mode", !capturedTop.isNaN())

      instrumentation.runOnMainSync { launchedActivity.setFloatingNavBarEnabled(false) }
      assertTrue(
        waitUntil(instrumentation) {
          (navView as FloatingNavigationBar).currentFloatingProgress == 0f
        }
      )
      var attachedTop = Float.NaN
      instrumentation.runOnMainSync { attachedTop = navView.firstNativeIndicatorTop() }
      assertEquals(attachedTop, capturedTop, 1f)
    } finally {
      instrumentation.runOnMainSync { activity?.finish() }
      appearanceSettings.isFloatingNavBar = originalFloatingNavigation
      instrumentation.removeMonitor(monitor)
      instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }
  }

  @Test
  fun appbarLiftStateSurvivesAppearanceLayoutChanges() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
    val originalBlur = appearanceSettings.isBlurDesign
    val originalFloating = appearanceSettings.isFloatingNavBar
    var activity: MainActivity? = null
    try {
      assertTrue(instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_90))
      instrumentation.targetContext.startActivity(
        Intent(instrumentation.targetContext, MainActivity::class.java)
          .setAction(Intent.ACTION_APPLICATION_PREFERENCES)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
      )
      val launchedActivity = instrumentation.waitForMonitorWithTimeout(monitor, 10_000L) as MainActivity
      activity = launchedActivity
      assertTrue(
        waitUntil(instrumentation) {
          launchedActivity.settingsFragment()?.let { settings ->
            settings.isResumed && launchedActivity.settingsRecyclerView()?.isLaidOut == true
          } == true
        }
      )
      openAppearance(instrumentation, launchedActivity)
      instrumentation.runOnMainSync {
        if (launchedActivity.preferenceChecked(Constants.PREF_BLUR_DESIGN)) {
          launchedActivity.togglePreference(Constants.PREF_BLUR_DESIGN)
        }
      }
      assertTrue(
        waitUntil(instrumentation) {
          (launchedActivity.findViewById<View>(R.id.container) as? BlurCoordinatorLayout)?.blurEnabled == false
        }
      )
      instrumentation.runOnMainSync {
        val settingsList = requireNotNull(launchedActivity.settingsRecyclerView())
        settingsList.scrollBy(0, settingsList.height)
      }
      assertTrue(
        "AppBar did not lift after scrolling settings",
        waitUntil(instrumentation) {
          launchedActivity.findViewById<AppBarLayout>(R.id.appbar).isLifted
        }
      )

      instrumentation.runOnMainSync {
        launchedActivity.togglePreference(Constants.PREF_FLOATING_NAV_BAR)
      }
      assertAppbarRemainsLiftedDuringTransition(
        instrumentation,
        launchedActivity,
        "Toggling floating navigation cleared the lifted AppBar"
      )
      instrumentation.runOnMainSync {
        launchedActivity.togglePreference(Constants.PREF_FLOATING_NAV_BAR)
      }
      assertAppbarRemainsLiftedDuringTransition(
        instrumentation,
        launchedActivity,
        "Toggling floating navigation back cleared the lifted AppBar"
      )

      instrumentation.runOnMainSync {
        launchedActivity.togglePreference(Constants.PREF_BLUR_DESIGN)
      }
      assertAppbarVisualStateRemainsRaised(
        instrumentation,
        launchedActivity,
        "Enabling blur cleared the raised AppBar"
      )
      assertTrue(
        waitUntil(instrumentation) {
          (launchedActivity.findViewById<View>(R.id.container) as? BlurCoordinatorLayout)?.blurEnabled == true
        }
      )
      val blurContainer = launchedActivity.findViewById<BlurCoordinatorLayout>(R.id.container)
      instrumentation.runOnMainSync {
        launchedActivity.togglePreference(Constants.PREF_FLOATING_NAV_BAR)
      }
      assertAppbarVisualStateRemainsRaised(
        instrumentation,
        launchedActivity,
        "Toggling floating navigation under blur cleared the raised AppBar"
      )
      instrumentation.runOnMainSync {
        launchedActivity.togglePreference(Constants.PREF_FLOATING_NAV_BAR)
      }
      assertAppbarVisualStateRemainsRaised(
        instrumentation,
        launchedActivity,
        "Toggling floating navigation back under blur cleared the raised AppBar"
      )
      instrumentation.runOnMainSync {
        launchedActivity.togglePreference(Constants.PREF_BLUR_DESIGN)
      }
      assertAppbarVisualStateRemainsRaised(
        instrumentation,
        launchedActivity,
        "Disabling blur cleared the lifted AppBar"
      )
      assertSame(
        "Disabling blur reattached the AppBar through a new parent",
        blurContainer,
        launchedActivity.findViewById<View>(R.id.container)
      )
    } finally {
      instrumentation.runOnMainSync { activity?.finish() }
      appearanceSettings.isBlurDesign = originalBlur
      appearanceSettings.isFloatingNavBar = originalFloating
      instrumentation.removeMonitor(monitor)
      instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }
  }

  @Test
  fun preferenceRemainsVisibleWhenSettingsFragmentIsRestoredAfterRotation() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val initialMonitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
    var recreationMonitor: Instrumentation.ActivityMonitor? = null
    var activity: MainActivity? = null
    try {
      assertTrue(instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0))
      instrumentation.targetContext.startActivity(
        Intent(instrumentation.targetContext, MainActivity::class.java)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
      )
      val initialActivity = instrumentation.waitForMonitorWithTimeout(initialMonitor, 10_000L) as MainActivity
      activity = initialActivity
      instrumentation.runOnMainSync {
        initialActivity.findViewById<NavigationBarView>(R.id.nav_view).selectedItemId = R.id.navigation_settings
      }
      openAppearance(instrumentation, initialActivity)
      assertTrue(waitUntil(instrumentation) { initialActivity.floatingNavigationPreferenceVisible() })

      recreationMonitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
      assertTrue(instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_90))
      val recreatedActivity = instrumentation.waitForMonitorWithTimeout(recreationMonitor, 10_000L) as? MainActivity
      assertNotNull("MainActivity was not recreated after rotation", recreatedActivity)
      activity = recreatedActivity
      assertTrue(
        "Floating navigation preference disappeared after SettingsFragment restoration",
        waitUntil(instrumentation) { recreatedActivity?.floatingNavigationPreferenceVisible() == true }
      )
    } finally {
      instrumentation.runOnMainSync { activity?.finish() }
      recreationMonitor?.let(instrumentation::removeMonitor)
      instrumentation.removeMonitor(initialMonitor)
      instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }
  }

  @Test
  fun landscapeBlurCanvasExtendsBehindFloatingRail() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val initialMonitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
    var recreationMonitor: Instrumentation.ActivityMonitor? = null
    var activity: MainActivity? = null
    try {
      assertTrue(instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_0))
      instrumentation.targetContext.startActivity(
        Intent(instrumentation.targetContext, MainActivity::class.java)
          .setAction(Intent.ACTION_APPLICATION_PREFERENCES)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
      )
      val initialActivity = instrumentation.waitForMonitorWithTimeout(initialMonitor, 10_000L) as MainActivity
      activity = initialActivity
      assertTrue(waitUntil(instrumentation) { initialActivity.findViewById<View>(R.id.container).isLaidOut })

      recreationMonitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
      assertTrue(instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_FREEZE_90))
      val launchedActivity = instrumentation.waitForMonitorWithTimeout(recreationMonitor, 10_000L) as MainActivity
      activity = launchedActivity
      assertTrue(
        waitUntil(instrumentation) {
          launchedActivity.findViewById<View>(R.id.container).isLaidOut &&
            launchedActivity.findViewById<View>(R.id.nav_view).isLaidOut
        }
      )
      instrumentation.runOnMainSync {
        launchedActivity.setBlurDesignEnabled(true)
        launchedActivity.setFloatingNavBarEnabled(true)
      }
      assertTrue(
        "Landscape blur canvas did not cover the area behind the floating rail",
        waitUntil(instrumentation) {
          val container = launchedActivity.findViewById<View>(R.id.container)
          val rail = launchedActivity.findViewById<View>(R.id.nav_view)
          container.left == 0 && container.paddingStart == rail.right
        }
      )
    } finally {
      instrumentation.runOnMainSync { activity?.finish() }
      recreationMonitor?.let(instrumentation::removeMonitor)
      instrumentation.removeMonitor(initialMonitor)
      instrumentation.uiAutomation.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }
  }

  private fun openAppearance(instrumentation: Instrumentation, activity: MainActivity) {
    assertTrue(waitUntil(instrumentation) { activity.settingsFragment()?.isResumed == true })
    instrumentation.runOnMainSync {
      val settings = requireNotNull(activity.settingsFragment())
      (settings.parentFragment as SettingsContainerFragment).openAppearance()
    }
    assertTrue(
      waitUntil(instrumentation) {
        val settings = activity.settingsFragment()
        settings is AppearanceSettingsFragment && settings.isResumed && settings.listView.childCount > 0
      }
    )
  }

  private fun MainActivity.floatingNavigationPreferenceVisible(): Boolean {
    val settings = settingsFragment() ?: return false
    return settings.findPreference<androidx.preference.Preference>(Constants.PREF_FLOATING_NAV_BAR)?.isVisible == true
  }

  private fun MainActivity.settingsRecyclerView(): RecyclerView? {
    return settingsFragment()?.view?.findViewById(android.R.id.list)
  }

  private fun MainActivity.settingsFragment(): BaseSettingsFragment? {
    return supportFragmentManager.fragments.firstNotNullOfOrNull { it.findSettingsFragment() }
  }

  private fun MainActivity.preferenceChecked(key: String): Boolean {
    return requireNotNull(settingsFragment()?.findPreference<TwoStatePreference>(key)).isChecked
  }

  private fun MainActivity.togglePreference(key: String) {
    val preference = requireNotNull(settingsFragment()?.findPreference<TwoStatePreference>(key))
    val checked = !preference.isChecked
    check(preference.callChangeListener(checked))
    preference.isChecked = checked
  }

  private fun NavigationBarView.capturedNormalIndicatorTop(): Float {
    val controller = javaClass.getDeclaredField("thumbController").run {
      isAccessible = true
      get(this@capturedNormalIndicatorTop)
    }
    return controller.javaClass.getDeclaredField("normalIndicatorTop").run {
      isAccessible = true
      getFloat(controller)
    }
  }

  private fun NavigationBarView.firstNativeIndicatorTop(): Float {
    return nativeIndicatorTop(menu.getItem(0).itemId)
  }

  private fun NavigationBarView.nativeIndicatorTop(itemId: Int): Float {
    val item = requireNotNull(findViewById<View>(itemId))
    val indicator = requireNotNull(item.findViewById<View>(MaterialR.id.navigation_bar_item_active_indicator_view))
    val bounds = Rect(0, 0, indicator.width, indicator.height)
    offsetDescendantRectToMyCoords(indicator, bounds)
    return bounds.top.toFloat()
  }

  private fun NavigationBarView.nativeIndicatorReady(itemId: Int): Boolean {
    val item = findViewById<View>(itemId) ?: return false
    val indicator = item.findViewById<View>(MaterialR.id.navigation_bar_item_active_indicator_view) ?: return false
    return indicator.width > 0 && indicator.height > 0
  }

  private fun assertAppbarRemainsLiftedDuringTransition(
    instrumentation: Instrumentation,
    activity: MainActivity,
    message: String
  ) {
    val isLifted = AtomicBoolean(false)
    val startedAt = SystemClock.uptimeMillis()
    var state = ""
    val deadline = SystemClock.uptimeMillis() + 1_000L
    while (SystemClock.uptimeMillis() < deadline) {
      instrumentation.runOnMainSync {
        val appbar = activity.findViewById<AppBarLayout>(R.id.appbar)
        val recyclerView = activity.settingsRecyclerView()
        isLifted.set(appbar.isLifted)
        state =
          "after ${SystemClock.uptimeMillis() - startedAt} ms; " +
          "liftOnScroll=${appbar.isLiftOnScroll}; " +
          "container=${activity.findViewById<View>(R.id.container).javaClass.simpleName}; " +
          "canScrollUp=${recyclerView?.canScrollVertically(-1)}; " +
          "children=${recyclerView?.childCount}; layoutRequested=${recyclerView?.isLayoutRequested}"
      }
      assertTrue("$message ($state)", isLifted.get())
      SystemClock.sleep(16L)
    }
  }

  private fun assertAppbarVisualStateRemainsRaised(
    instrumentation: Instrumentation,
    activity: MainActivity,
    message: String
  ) {
    val remainsRaised = AtomicBoolean(false)
    val startedAt = SystemClock.uptimeMillis()
    var state = ""
    val deadline = SystemClock.uptimeMillis() + 1_000L
    while (SystemClock.uptimeMillis() < deadline) {
      instrumentation.runOnMainSync {
        val appbar = activity.findViewById<AppBarLayout>(R.id.appbar)
        val container = activity.findViewById<View>(R.id.container)
        val underlaps = (container as? BlurCoordinatorLayout)?.let {
          BlurCoordinatorLayout::class.java.getDeclaredField("contentUnderlapsAppbar").run {
            isAccessible = true
            getBoolean(it)
          }
        }
        remainsRaised.set(appbar.isLifted || underlaps == true)
        state =
          "after ${SystemClock.uptimeMillis() - startedAt} ms; " +
          "lifted=${appbar.isLifted}; underlaps=$underlaps; container=${container.javaClass.simpleName}"
      }
      assertTrue("$message ($state)", remainsRaised.get())
      SystemClock.sleep(16L)
    }
  }

  private fun Fragment.findSettingsFragment(): BaseSettingsFragment? {
    if (!isAdded) return null
    if (this is BaseSettingsFragment && view != null) return this
    return childFragmentManager.fragments.firstNotNullOfOrNull { it.findSettingsFragment() }
  }

  private fun waitUntil(
    instrumentation: Instrumentation,
    condition: () -> Boolean
  ): Boolean {
    val conditionMet = AtomicBoolean(false)
    val deadline = SystemClock.uptimeMillis() + 10_000L
    while (!conditionMet.get() && SystemClock.uptimeMillis() < deadline) {
      instrumentation.runOnMainSync { conditionMet.set(condition()) }
      if (!conditionMet.get()) SystemClock.sleep(16L)
    }
    return conditionMet.get()
  }
}
