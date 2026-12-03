package com.absinthe.libchecker.domain.about.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.fragment.app.Fragment
import androidx.preference.PreferenceGroupAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.platform.view.inspector.WindowInspectorCompat
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.home.ui.MainActivity
import com.absinthe.libchecker.domain.settings.ui.SettingsContainerFragment
import com.absinthe.libchecker.domain.settings.ui.SettingsFragment
import com.absinthe.libchecker.view.app.BlurCoordinatorLayout
import com.absinthe.libchecker.view.app.WrappingRowLayout
import com.absinthe.libchecker.view.drawable.G2PillDrawable
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationBarView
import com.mikepenz.aboutlibraries.Libs
import com.mikepenz.aboutlibraries.entity.Library
import com.mikepenz.aboutlibraries.entity.License
import com.mikepenz.aboutlibraries.util.withJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AboutSettingsInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext

  @Test
  fun aboutRestoresInSettingsAndUpBackAndTabSelectionReturnToTheRoot() {
    launchSettings().use { scenario ->
      scenario.openAbout()
      scenario.recreate()
      scenario.await { it.settingsPage() is AboutFragment && it.toolbarShowsAbout() && it.hasExpectedAboutNavigation() }
      scenario.onActivity { activity ->
        val toolbar = activity.findViewById<Toolbar>(R.id.toolbar)
        val up = toolbar.children.filterIsInstance<ImageButton>().single { it.drawable === toolbar.navigationIcon }
        assertTrue(up.performClick())
      }
      scenario.await {
        it.settingsPage() is SettingsFragment && it.findViewById<Toolbar>(R.id.toolbar).navigationIcon == null &&
          it.findViewById<View>(R.id.nav_view).isShown
      }
      scenario.openAbout()
      scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
      scenario.await { it.settingsPage() is SettingsFragment && it.findViewById<View>(R.id.nav_view).isShown }
      scenario.openAbout()
      scenario.onActivity { it.findViewById<NavigationBarView>(R.id.nav_view).selectedItemId = R.id.navigation_app_list }
      scenario.await {
        it.findViewById<NavigationBarView>(R.id.nav_view).selectedItemId == R.id.navigation_app_list &&
          it.findViewById<Toolbar>(R.id.toolbar).navigationIcon == null
      }
      scenario.onActivity { it.findViewById<NavigationBarView>(R.id.nav_view).selectedItemId = R.id.navigation_settings }
      scenario.await { it.settingsPage() is SettingsFragment && it.findViewById<View>(R.id.nav_view).isShown }
    }
  }

  @Test
  fun selectingBundledShapesDisplaysItsAuthorWebsiteAndFullLicenseOffline() {
    val libraries = Libs.Builder().withJson(context, R.raw.aboutlibraries).build().libraries
    val index = libraries.indexOfFirst { it.uniqueId == "com.kyant:shapes" }
    assertTrue(index >= 0)
    val library = libraries[index]
    val license = requireNotNull(library.licenses.single { it.spdxId == "Apache-2.0" }.licenseContent)
    assertTrue(license.contains("TERMS AND CONDITIONS"))

    launchSettings().use { scenario ->
      scenario.openAbout()
      val position = index + 1 // The first row contains the app information.
      scenario.await {
        (it.settingsPage() as? AboutFragment)?.binding?.root?.adapter?.itemCount == libraries.size + 1
      }
      scenario.onActivity {
        val list = (it.settingsPage() as AboutFragment).binding.root
        assertTrue(list.canScrollVertically(1))
        list.scrollToPosition(position)
      }
      var libraryView: View? = null
      scenario.await {
        libraryView = (it.settingsPage() as AboutFragment).binding.root.findViewHolderForAdapterPosition(position)?.itemView
        libraryView?.isShown == true
      }
      scenario.onActivity { assertTrue(requireNotNull(libraryView).performClick()) }
      scenario.await {
        WindowInspectorCompat.getGlobalWindowViews().any { window ->
          val message = window.findViewById<TextView>(android.R.id.message)?.text
          val website = window.findViewById<TextView>(android.R.id.button3)
          message != null && message.contains(license) && message.contains("Kyant") &&
            message.contains(library.uniqueId) && website?.isShown == true &&
            website.text == context.getString(R.string.about_website)
        }
      }
    }
  }

  @Test
  fun draggingAtTheOuterEdgeFastScrollsPastTheInsetLicenseCards() {
    launchSettings().use { scenario ->
      scenario.openAbout()
      scenario.await {
        val list = (it.settingsPage() as AboutFragment).binding.root
        list.findViewHolderForAdapterPosition(1)?.itemView?.isLaidOut == true && list.canScrollVertically(1)
      }
      scenario.onActivity {
        val list = (it.settingsPage() as AboutFragment).binding.root
        val row = requireNotNull(list.findViewHolderForAdapterPosition(1)).itemView
        val inset = list.resources.getDimensionPixelSize(R.dimen.normal_padding)
        assertEquals(inset, row.left)
        assertEquals(list.width - inset, row.right)
        val edge = if (list.layoutDirection == View.LAYOUT_DIRECTION_RTL) 1f else list.width - 1f
        val start = SystemClock.uptimeMillis()
        fun touch(action: Int, y: Float) {
          val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, edge, y, 0)
          list.dispatchTouchEvent(event)
          event.recycle()
        }
        val bottom = (list.height - list.paddingBottom - 1).toFloat()
        touch(MotionEvent.ACTION_DOWN, list.height / 3f)
        touch(MotionEvent.ACTION_MOVE, list.height / 2f)
        touch(MotionEvent.ACTION_MOVE, bottom)
        touch(MotionEvent.ACTION_UP, bottom)
      }
      scenario.await {
        val list = (it.settingsPage() as AboutFragment).binding.root
        (list.layoutManager as LinearLayoutManager).findLastVisibleItemPosition() >= requireNotNull(list.adapter).itemCount * 3 / 4
      }
    }
  }

  @Test
  fun licenseRowsStayCompactAtLargeFontScaleAndScrollWithTheHeader() {
    val apache = License(name = "Apache License 2.0", url = null, spdxId = "Apache-2.0", hash = "apache")
    val namedLicense = License(name = "License with a long display name", url = null, hash = "named")
    val multiple = Library(
      uniqueId = "with-two-licenses",
      name = "Long library name ".repeat(40),
      artifactVersion = "Long version ".repeat(40),
      description = null,
      website = null,
      developers = emptyList(),
      organization = null,
      scm = null,
      licenses = setOf(apache, namedLicense)
    )
    val missing = multiple.copy(uniqueId = "without-licenses", licenses = emptySet())
    val single = multiple.copy(uniqueId = "with-one-license", licenses = setOf(apache))
    launchSettings().use { scenario ->
      scenario.openAbout()
      scenario.await { ((it.settingsPage() as AboutFragment).binding.root.adapter?.itemCount ?: 0) > 1 }
      scenario.onActivity { activity ->
        val list = (activity.settingsPage() as AboutFragment).binding.root
        assertTrue(list.findViewHolderForAdapterPosition(0)?.itemView?.findViewById<View>(R.id.version) != null)
        val configuration = Configuration(activity.resources.configuration).apply {
          fontScale = 2f
          densityDpi = DisplayMetrics.DENSITY_MEDIUM
        }
        val themed = ContextThemeWrapper(activity.createConfigurationContext(configuration), R.style.AppTheme).apply {
          theme.applyStyle(R.style.ThemeOverlay, true)
        }
        val parent = RecyclerView(themed).apply { layoutManager = LinearLayoutManager(themed) }
        val adapter = LicenseAdapter {}.apply { setList(listOf(multiple, missing, single)) }
        parent.adapter = adapter
        val holder = adapter.createViewHolder(parent, adapter.getItemViewType(0))
        adapter.bindViewHolder(holder, 0)
        val largeRow = holder.itemView
        assertEquals(2f, largeRow.resources.configuration.fontScale)
        assertEquals(DisplayMetrics.DENSITY_MEDIUM, largeRow.resources.displayMetrics.densityDpi)
        val title = largeRow.findViewById<TextView>(android.R.id.title)
        val summary = largeRow.findViewById<TextView>(android.R.id.summary)
        val licenses = largeRow.findViewById<WrappingRowLayout>(R.id.about_library_licenses)
        largeRow.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        largeRow.layout(0, 0, largeRow.measuredWidth, largeRow.measuredHeight)
        assertEquals(1, title.lineCount)
        assertEquals(2, summary.lineCount)
        assertTrue(summary.layout.getEllipsisCount(1) > 0)
        val labels = licenses.children.map { it as TextView }.toList()
        assertEquals(setOf("Apache-2.0", namedLicense.name), labels.map { it.text.toString() }.toSet())
        assertTrue(licenses.top >= summary.bottom)
        val expectedTextSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, themed.resources.displayMetrics)
        labels.forEach { label ->
          val name = label.text.toString()
          assertEquals(expectedTextSize, label.textSize, 0.5f)
          assertEquals(8, label.paddingStart)
          assertEquals(8, label.paddingEnd)
          assertEquals(2, label.paddingTop)
          assertEquals(2, label.paddingBottom)
          assertEquals(4, (label.layoutParams as ViewGroup.MarginLayoutParams).marginEnd)
          assertFalse(summary.text.contains(name))
          assertEquals(1, largeRow.contentDescription.toString().split(name).size - 1)
          assertTrue(label.background is G2PillDrawable)
          assertTrue(label.left >= 0 && label.right <= licenses.width)
          assertTrue(label.bottom <= licenses.height)
          assertTrue(label.lineCount > 0 && (0 until label.lineCount).all { label.layout.getEllipsisCount(it) == 0 })
          assertEquals(name.length, label.layout.getLineEnd(label.lineCount - 1))
        }
        assertEquals(4, labels[1].top - labels[0].bottom)

        adapter.bindViewHolder(holder, 1)
        assertEquals(View.GONE, licenses.visibility)
        assertFalse(largeRow.contentDescription.contains("Apache-2.0"))
        adapter.bindViewHolder(holder, 2)
        assertEquals(View.VISIBLE, licenses.visibility)
        assertEquals("Apache-2.0", (licenses.children.single { it.visibility == View.VISIBLE } as TextView).text.toString())
        list.scrollToPosition(requireNotNull(list.adapter).itemCount - 1)
      }
      scenario.await {
        val list = (it.settingsPage() as AboutFragment).binding.root
        list.findViewHolderForAdapterPosition(0) == null &&
          list.findViewHolderForAdapterPosition(requireNotNull(list.adapter).itemCount - 1)?.itemView?.isShown == true
      }
    }
  }

  @Test
  @SdkSuppress(minSdkVersion = 33)
  fun appBarFollowsTheVisibleSettingsListWithAndWithoutBlur() {
    val underlap = BlurCoordinatorLayout::class.java.getDeclaredField("contentUnderlapsAppbar").apply { isAccessible = true }
    launchSettings().use { scenario ->
      scenario.onActivity { it.setBlurDesignEnabled(true) }
      scenario.openAbout()
      scenario.await {
        val list = (it.settingsPage() as AboutFragment).binding.root
        val bar = it.findViewById<AppBarLayout>(R.id.appbar)
        list.paddingTop >= bar.height && list.canScrollVertically(1) &&
          bar.background.alpha == 0 && !underlap.getBoolean(it.findViewById<View>(R.id.container))
      }
      scenario.onActivity { (it.settingsPage() as AboutFragment).binding.root.scrollBy(0, 500) }
      scenario.await {
        it.hasExpectedAboutNavigation() && underlap.getBoolean(it.findViewById<View>(R.id.container)) &&
          !it.findViewById<AppBarLayout>(R.id.appbar).isLifted
      }
      scenario.onActivity { (it.settingsPage() as AboutFragment).binding.root.scrollToPosition(0) }
      scenario.await { !underlap.getBoolean(it.findViewById<View>(R.id.container)) }
      scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
      scenario.await {
        val list = (it.settingsPage() as? SettingsFragment)?.listView
        list?.canScrollVertically(-1) == true && underlap.getBoolean(it.findViewById<View>(R.id.container))
      }
      scenario.onActivity { it.setBlurDesignEnabled(false) }
      scenario.openAbout()
      scenario.await { !it.findViewById<BlurCoordinatorLayout>(R.id.container).blurEnabled }
      scenario.onActivity { (it.settingsPage() as AboutFragment).binding.root.scrollBy(0, 500) }
      scenario.await { it.findViewById<AppBarLayout>(R.id.appbar).isLifted }
    }
  }

  private fun launchSettings(): ActivityScenario<MainActivity> = ActivityScenario.launch(Intent(context, MainActivity::class.java).setAction(Intent.ACTION_APPLICATION_PREFERENCES))

  private fun MainActivity.settingsPage(): Fragment? = supportFragmentManager.fragments
    .filterIsInstance<SettingsContainerFragment>().firstOrNull()
    ?.childFragmentManager?.findFragmentById(R.id.settings_content)?.takeIf { it.isResumed }

  private fun MainActivity.hasExpectedAboutNavigation(): Boolean {
    val navigation = findViewById<NavigationBarView>(R.id.nav_view)
    return if (navigation is BottomNavigationView) navigation.visibility == View.GONE else navigation.isShown
  }

  private fun MainActivity.toolbarShowsAbout(): Boolean {
    val toolbar = findViewById<Toolbar>(R.id.toolbar)
    return toolbar.navigationIcon != null &&
      toolbar.descendants.filterIsInstance<TextView>().any { it.text == getString(R.string.settings_about) }
  }

  private fun ActivityScenario<MainActivity>.openAbout() {
    await { (it.settingsPage() as? SettingsFragment)?.listView?.adapter is PreferenceGroupAdapter }
    var position = -1
    onActivity {
      val list = (it.settingsPage() as SettingsFragment).listView
      position = (list.adapter as PreferenceGroupAdapter).getPreferenceAdapterPosition(Constants.PREF_ABOUT)
      assertTrue(position >= 0)
      list.scrollToPosition(position)
    }
    await {
      val list = (it.settingsPage() as? SettingsFragment)?.listView
      list?.findViewHolderForAdapterPosition(position)?.itemView?.isShown == true
    }
    onActivity {
      val root = it.settingsPage() as SettingsFragment
      assertTrue(requireNotNull(root.listView.findViewHolderForAdapterPosition(position)).itemView.performClick())
    }
    await { it.settingsPage() is AboutFragment && it.toolbarShowsAbout() && it.hasExpectedAboutNavigation() }
    onActivity { assertEquals(R.id.navigation_settings, it.findViewById<NavigationBarView>(R.id.nav_view).selectedItemId) }
  }

  private fun ActivityScenario<MainActivity>.await(condition: (MainActivity) -> Boolean) {
    val deadline = SystemClock.uptimeMillis() + 10_000L
    do {
      var ready = false
      onActivity { ready = condition(it) }
      if (ready) return
      SystemClock.sleep(16)
    } while (SystemClock.uptimeMillis() < deadline)
    throw AssertionError("Settings navigation did not reach the expected state")
  }
}
