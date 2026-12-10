package com.absinthe.libchecker.domain.home

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.appcompat.view.ContextThemeWrapper
import androidx.appcompat.widget.Toolbar
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.home.ui.HomeImeAnimationController
import com.absinthe.libchecker.domain.home.ui.MainActivity
import com.absinthe.libchecker.domain.settings.repository.AppearanceSettingsRepository
import com.absinthe.libchecker.utils.extensions.addBackStateHandler
import com.absinthe.libchecker.utils.extensions.isKeyboardShowing
import com.absinthe.libchecker.view.app.FloatingBottomNavigationView
import com.absinthe.libchecker.view.app.InvalidatingHideBottomViewOnScrollBehavior
import com.google.android.material.navigation.NavigationBarView
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class HomeImeNavigationInstrumentedTest {
  private val appearanceSettings: AppearanceSettingsRepository get() = GlobalContext.get().get()

  @Test
  fun backStateReadsWindowOnMainThread() {
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      val mainThreadChecks = LinkedBlockingQueue<Boolean>()
      scenario.onActivity { activity ->
        activity.onBackPressedDispatcher.addBackStateHandler(
          lifecycleOwner = activity,
          enabledState = {
            mainThreadChecks.offer(Looper.myLooper() == Looper.getMainLooper())
            false
          },
          handler = {}
        )
      }
      assertEquals(true, mainThreadChecks.poll(5, TimeUnit.SECONDS))
    }
  }

  @Test
  fun selectionAnimationFollowsResizedNavigationInBothLayoutDirections() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
        lateinit var nav: FloatingBottomNavigationView
        var resizedDuringAnimation = false
        scenario.onActivity { activity ->
          nav = FloatingBottomNavigationView(activity).apply {
            layoutDirection = direction
            inflateMenu(R.menu.bottom_nav_menu)
            isFloating = true
            setFloatingProgress(1f)
          }
          activity.addContentView(nav, FrameLayout.LayoutParams(400, 200))
        }
        instrumentation.waitForIdleSync()
        scenario.onActivity {
          assertEquals(400, nav.width)
          val thumb = nav.getChildAt(0)
          nav.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
              val translation = kotlin.math.abs(thumb.translationX)
              if (translation > 0f && translation < 200f) {
                resizedDuringAnimation = true
                nav.viewTreeObserver.removeOnPreDrawListener(this)
                nav.layoutParams = nav.layoutParams.apply { width = 800 }
              }
              return true
            }
          })
          nav.setSelectedIndex(2)
        }
        SystemClock.sleep(700)
        scenario.onActivity {
          try {
            assertTrue("The resize must overlap the selection animation", resizedDuringAnimation)
            assertEquals(800, nav.width)
            val sign = if (direction == View.LAYOUT_DIRECTION_RTL) -1f else 1f
            assertEquals("The thumb must use the final item width", sign * 400f, nav.getChildAt(0).translationX, 1f)
          } finally {
            (nav.parent as ViewGroup).removeView(nav)
          }
        }
      }
    }
  }

  @Test
  fun closingImeRestoresHiddenBehaviorStateAndVisibility() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    instrumentation.runOnMainSync {
      val configuration = Configuration(instrumentation.targetContext.resources.configuration).apply {
        orientation = Configuration.ORIENTATION_PORTRAIT
      }
      val context = ContextThemeWrapper(instrumentation.targetContext.createConfigurationContext(configuration), R.style.AppTheme)
      val root = CoordinatorLayout(context)
      val nav = FloatingBottomNavigationView(context)
      root.addView(nav, CoordinatorLayout.LayoutParams(800, 160))
      val behavior = InvalidatingHideBottomViewOnScrollBehavior()
      val controller = HomeImeAnimationController(root, nav, { true }, { behavior.slideUp(nav, false) }, {})
      fun dispatchIme(bottom: Int) {
        ViewCompat.dispatchApplyWindowInsets(
          root,
          WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 24, 0, 24))
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, bottom))
            .setVisible(WindowInsetsCompat.Type.ime(), bottom > 0)
            .build()
        )
      }
      try {
        behavior.slideDown(nav, false)
        dispatchIme(600)
        assertTrue(controller.miniActive)
        assertTrue(behavior.isScrolledUp)
        assertEquals(View.VISIBLE, nav.visibility)
        assertEquals(-576f, nav.translationY, 0.01f)
        // Reproduce a stale hidden state from an external animation before IME dismissal.
        behavior.slideDown(nav, false)
        assertEquals(View.INVISIBLE, nav.visibility)
        dispatchIme(0)
        assertFalse(controller.miniActive)
        assertTrue(behavior.isScrolledUp)
        assertEquals(View.VISIBLE, nav.visibility)
        assertEquals(0f, nav.translationY, 0.01f)
        assertTrue(nav.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS)
      } finally {
        controller.dispose()
      }
    }
  }

  @Test
  fun listsFollowImeWhileTabsSwitchAndMiniNavigationRestores() {
    val originalFloating = appearanceSettings.isFloatingNavBar
    appearanceSettings.isFloatingNavBar = true
    try {
      ActivityScenario.launch(MainActivity::class.java).use { scenario ->
        fun awaitState(message: String, condition: (MainActivity) -> Boolean) {
          val deadline = SystemClock.uptimeMillis() + 30_000
          while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            scenario.onActivity { ready = condition(it) }
            if (ready) return
            SystemClock.sleep(50)
          }
          throw AssertionError(message)
        }
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        awaitState("Portrait layout unavailable") {
          it.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
            it.findViewById<View>(R.id.nav_view) is FloatingBottomNavigationView
        }
        scenario.onActivity { it.findViewById<NavigationBarView>(R.id.nav_view).selectedItemId = R.id.navigation_app_list }
        fun findList(view: View): RecyclerView? {
          if (view is RecyclerView && view.id == android.R.id.list && view.getGlobalVisibleRect(android.graphics.Rect())) return view
          if (view is ViewGroup) for (index in 0 until view.childCount) findList(view.getChildAt(index))?.let { return it }
          return null
        }
        for ((source, target) in listOf(R.id.navigation_app_list to R.id.navigation_snapshot, R.id.navigation_snapshot to R.id.navigation_app_list)) {
          awaitState("Search unavailable") {
            it.findViewById<NavigationBarView>(R.id.nav_view).selectedItemId == source &&
              it.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.search)?.isVisible == true &&
              findList(it.window.decorView) != null
          }
          SystemClock.sleep(600)
          val paddings = mutableListOf<Int>()
          val listener = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ -> paddings.add(view.paddingBottom) }
          var normalWidth = 0
          var normalHeight = 0
          lateinit var list: RecyclerView
          scenario.onActivity {
            val nav = it.findViewById<FloatingBottomNavigationView>(R.id.nav_view)
            normalWidth = nav.width
            normalHeight = nav.height
            list = checkNotNull(findList(it.window.decorView))
            list.addOnLayoutChangeListener(listener)
            it.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.search).expandActionView()
          }
          awaitState("Mini navigation did not appear") { it.findViewById<FloatingBottomNavigationView>(R.id.nav_view).miniProgress >= 0.99f }
          SystemClock.sleep(400)
          scenario.onActivity {
            val nav = it.findViewById<FloatingBottomNavigationView>(R.id.nav_view)
            val parent = nav.parent as CoordinatorLayout
            val behavior = (nav.layoutParams as CoordinatorLayout.LayoutParams).behavior as InvalidatingHideBottomViewOnScrollBehavior
            val offset = nav.translationY
            for (type in listOf(ViewCompat.TYPE_TOUCH, ViewCompat.TYPE_NON_TOUCH)) {
              assertFalse(behavior.onStartNestedScroll(parent, nav, list, list, ViewCompat.SCROLL_AXIS_VERTICAL, type))
              for (dy in listOf(80, -80)) {
                behavior.onNestedScroll(parent, nav, list, 0, dy, 0, 0, type, IntArray(2))
              }
            }
            behavior.slideDown(nav, false)
            assertTrue(behavior.isScrolledUp)
            assertEquals(View.VISIBLE, nav.visibility)
            assertEquals(offset, nav.translationY, 0.01f)
          }
          var overlappingAnimations = false
          lateinit var animationObserver: android.view.ViewTreeObserver.OnPreDrawListener
          scenario.onActivity {
            val nav = it.findViewById<FloatingBottomNavigationView>(R.id.nav_view)
            val pager = it.findViewById<androidx.viewpager2.widget.ViewPager2>(R.id.viewpager)
            animationObserver = android.view.ViewTreeObserver.OnPreDrawListener {
              if (nav.miniProgress > 0f && nav.miniProgress < 1f && pager.alpha < 1f) overlappingAnimations = true
              true
            }
            pager.viewTreeObserver.addOnPreDrawListener(animationObserver)
            val density = it.resources.displayMetrics.density
            assertTrue("Mini navigation is materially narrower", nav.width < normalWidth * 0.8)
            assertTrue("Mini navigation is shorter", nav.height < normalHeight)
            assertTrue("Keep a 48dp touch target", nav.height >= 48 * density - 1)
            assertEquals(4, nav.menu.size())
            val position = IntArray(2)
            nav.getLocationOnScreen(position)
            assertTrue("Search keyboard is visible", it.isKeyboardShowing())
            val root = it.window.decorView
            val imeBottom = ViewCompat.getRootWindowInsets(root)!!.getInsets(WindowInsetsCompat.Type.ime()).bottom
            assertTrue("Navigation remains above IME", position[1] + nav.height <= root.height - imeBottom + 2)
            val navTop = position[1]
            list.getLocationOnScreen(position)
            val visibleBottom = it.appListVisibleBottom(list)
            assertTrue("The readable list ends above the keyboard and navigation", position[1] + visibleBottom <= navTop)
            assertTrue("The keyboard leaves readable rows", visibleBottom > list.paddingTop)
            assertTrue("List padding follows intermediate IME frames: $paddings", paddings.distinct().size > 2)
            paddings.clear()
            nav.findViewById<View>(R.id.navigation_settings).performClick()
            nav.findViewById<View>(target).performClick()
            assertEquals("Tab selection must respond immediately", target, nav.selectedItemId)
          }
          awaitState("Keyboard/tab transition did not finish") {
            val nav = it.findViewById<FloatingBottomNavigationView>(R.id.nav_view)
            nav.selectedItemId == target && nav.miniProgress == 0f &&
              it.findViewById<androidx.viewpager2.widget.ViewPager2>(R.id.viewpager).currentItem == (if (target == R.id.navigation_snapshot) 2 else 0) &&
              ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == false
          }
          SystemClock.sleep(500)
          scenario.onActivity {
            val nav = it.findViewById<FloatingBottomNavigationView>(R.id.nav_view)
            val pager = it.findViewById<androidx.viewpager2.widget.ViewPager2>(R.id.viewpager)
            assertFalse("Search keyboard is hidden", it.isKeyboardShowing())
            pager.viewTreeObserver.removeOnPreDrawListener(animationObserver)
            assertTrue("Page and keyboard transitions must overlap", overlappingAnimations)
            assertEquals(normalWidth, nav.width)
            assertEquals(normalHeight, nav.height)
            assertEquals(0f, nav.translationY, 0.01f)
            val thumb = nav.getChildAt(0)
            val selectedItem = nav.findViewById<View>(target)
            val selectedBounds = android.graphics.Rect(0, 0, selectedItem.width, selectedItem.height)
            nav.offsetDescendantRectToMyCoords(selectedItem, selectedBounds)
            assertEquals(
              "The thumb must settle over the selected tab after IME resizing",
              selectedBounds.exactCenterX(),
              thumb.x + thumb.width / 2f,
              1f
            )
            val behavior = (nav.layoutParams as CoordinatorLayout.LayoutParams).behavior as InvalidatingHideBottomViewOnScrollBehavior
            assertTrue(behavior.isScrolledUp)
            assertEquals(View.VISIBLE, nav.visibility)
            assertTrue(behavior.onStartNestedScroll(nav.parent as CoordinatorLayout, nav, list, list, ViewCompat.SCROLL_AXIS_VERTICAL, ViewCompat.TYPE_TOUCH))
            assertTrue("Closing IME also updates intermediate padding", paddings.distinct().size > 2)
            list.removeOnLayoutChangeListener(listener)
          }
        }
        scenario.onActivity { it.setFloatingNavBarEnabled(false) }
        SystemClock.sleep(500)
        scenario.onActivity { it.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.search).expandActionView() }
        awaitState("Keyboard did not open with floating navigation disabled") {
          ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        SystemClock.sleep(400)
        scenario.onActivity {
          assertEquals(0f, it.findViewById<FloatingBottomNavigationView>(R.id.nav_view).miniProgress)
          WindowCompat.getInsetsController(it.window, it.window.decorView).hide(WindowInsetsCompat.Type.ime())
        }
        awaitState("Keyboard did not close") {
          ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == false
        }
        scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        awaitState("Landscape navigation unavailable") {
          it.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
            it.findViewById<View>(R.id.nav_view) !is FloatingBottomNavigationView &&
            it.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.search)?.isVisible == true
        }
        scenario.onActivity { it.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.search).expandActionView() }
        awaitState("Landscape keyboard did not open") {
          ViewCompat.getRootWindowInsets(it.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        SystemClock.sleep(400)
        scenario.onActivity {
          assertEquals(0f, it.keyboardNavigationOffset, 0.01f)
          WindowCompat.getInsetsController(it.window, it.window.decorView).hide(WindowInsetsCompat.Type.ime())
          it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
      }
    } finally {
      appearanceSettings.isFloatingNavBar = originalFloating
    }
  }
}
