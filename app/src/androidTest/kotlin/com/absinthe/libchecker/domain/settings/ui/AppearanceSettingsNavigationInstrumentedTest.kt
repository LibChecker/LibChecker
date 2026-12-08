package com.absinthe.libchecker.domain.settings.ui

import android.content.Intent
import android.os.SystemClock
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.TwoStatePreference
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.constant.GlobalValues
import com.absinthe.libchecker.domain.app.list.presentation.AppListUiState
import com.absinthe.libchecker.domain.app.list.presentation.AppListViewModel
import com.absinthe.libchecker.domain.app.list.ui.AppListFragment
import com.absinthe.libchecker.domain.app.sync.AppListSyncCoordinator
import com.absinthe.libchecker.domain.home.ui.MainActivity
import com.google.android.material.navigation.NavigationBarView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.androidx.viewmodel.ext.android.getViewModel

@RunWith(AndroidJUnit4::class)
class AppearanceSettingsNavigationInstrumentedTest {
  @Test
  fun appearanceSurvivesRecreationAndReturnsToTheSameSettingsPosition() {
    val intent = Intent(InstrumentationRegistry.getInstrumentation().targetContext, MainActivity::class.java)
      .setAction(Intent.ACTION_APPLICATION_PREFERENCES)
    ActivityScenario.launch<MainActivity>(intent).use { scenario ->
      scenario.await { it.currentSettings() is SettingsFragment && it.currentSettings()?.listView?.childCount != 0 }
      var firstPosition = 0
      var firstTop = 0
      scenario.onActivity { activity ->
        val root = activity.currentSettings() as SettingsFragment
        assertNull(root.findPreference<Preference>(Constants.PREF_DARK_MODE))
        val general = requireNotNull(root.findPreference<PreferenceCategory>("normalCategory"))
        root.listView.scrollBy(0, 70)
        val layout = root.listView.layoutManager as LinearLayoutManager
        firstPosition = layout.findFirstVisibleItemPosition()
        firstTop = requireNotNull(layout.findViewByPosition(firstPosition)).top
        val entry = requireNotNull(general.findPreference<Preference>(APPEARANCE_PREFERENCE_KEY))
        assertTrue(entry.onPreferenceClickListener!!.onPreferenceClick(entry))
      }
      scenario.await { it.currentSettings() is AppearanceSettingsFragment && it.currentSettings()?.listView?.childCount != 0 }
      scenario.onActivity { activity ->
        val appearance = activity.currentSettings() as AppearanceSettingsFragment
        listOf(
          Constants.PREF_DARK_MODE,
          Constants.PREF_AMOLED_THEME,
          Constants.PREF_LOCALE,
          Constants.PREF_COLORFUL_ICON,
          Constants.PREF_BLUR_DESIGN,
          Constants.PREF_FLOATING_NAV_BAR
        ).forEach { assertNotNull(appearance.findPreference<Preference>(it)) }
        assertNull(appearance.findPreference<Preference>(Constants.PREF_SNAPSHOT_KEEP))
        assertNotNull(activity.findViewById<Toolbar>(R.id.toolbar).navigationIcon)
      }

      val original = GlobalValues.isFloatingNavBar
      try {
        scenario.onActivity { activity ->
          val preference = requireNotNull(activity.currentSettings()?.findPreference<TwoStatePreference>(Constants.PREF_FLOATING_NAV_BAR))
          assertTrue(preference.callChangeListener(!original))
          preference.isChecked = !original
        }
        scenario.recreate()
        scenario.await { it.currentSettings() is AppearanceSettingsFragment && it.currentSettings()?.listView?.childCount != 0 }
        scenario.onActivity { activity ->
          val preference = requireNotNull(activity.currentSettings()?.findPreference<TwoStatePreference>(Constants.PREF_FLOATING_NAV_BAR))
          assertEquals(!original, preference.isChecked)
          assertEquals(!original, GlobalValues.isFloatingNavBar)
          assertTrue(preference.callChangeListener(original))
          preference.isChecked = original
        }
      } finally {
        GlobalValues.isFloatingNavBar = original
      }
      scenario.onActivity { activity ->
        assertNotNull(activity.findViewById<Toolbar>(R.id.toolbar).navigationIcon)
        assertEquals(R.id.navigation_settings, activity.findViewById<NavigationBarView>(R.id.nav_view).selectedItemId)
        activity.onBackPressedDispatcher.onBackPressed()
      }
      scenario.await { it.currentSettings() is SettingsFragment && it.currentSettings()?.listView?.childCount != 0 }
      scenario.onActivity { activity ->
        val root = activity.currentSettings() as SettingsFragment
        val layout = root.listView.layoutManager as LinearLayoutManager
        assertEquals(firstPosition, layout.findFirstVisibleItemPosition())
        assertEquals(firstTop, requireNotNull(layout.findViewByPosition(firstPosition)).top)
        assertNull(activity.findViewById<Toolbar>(R.id.toolbar).navigationIcon)
        activity.settingsContainer().openAppearance()
      }
      scenario.await { it.currentSettings() is AppearanceSettingsFragment }
      scenario.onActivity { it.findViewById<NavigationBarView>(R.id.nav_view).selectedItemId = R.id.navigation_app_list }
      scenario.await {
        it.findViewById<NavigationBarView>(R.id.nav_view).selectedItemId == R.id.navigation_app_list &&
          it.findViewById<Toolbar>(R.id.toolbar).navigationIcon == null
      }
      scenario.onActivity { it.findViewById<NavigationBarView>(R.id.nav_view).selectedItemId = R.id.navigation_settings }
      scenario.await { it.currentSettings() is SettingsFragment && it.currentSettings()?.isResumed == true }
      scenario.onActivity { assertNull(it.binding.toolbar.navigationIcon) }
    }
  }

  @Test
  fun rapidSelectionSurvivesRecreationAndDoubleTapTargetsOnlyTheActiveList() {
    val intent = Intent(InstrumentationRegistry.getInstrumentation().targetContext, MainActivity::class.java)
      .setAction(Intent.ACTION_APPLICATION_PREFERENCES)
    ActivityScenario.launch<MainActivity>(intent).use { scenario ->
      scenario.await { it.currentSettings() is SettingsFragment }
      scenario.onActivity { activity ->
        val nav = activity.binding.navView as NavigationBarView
        nav.selectedItemId = R.id.navigation_classify
        nav.selectedItemId = R.id.navigation_snapshot
        nav.selectedItemId = R.id.navigation_app_list
      }
      fun activeList(activity: MainActivity) = (
        activity.supportFragmentManager.fragments
          .singleOrNull { it.isResumed } as? AppListFragment
        )?.binding?.list

      scenario.await { activeList(it)?.isShown == true && it.binding.viewpager.alpha == 1f }
      scenario.recreate()
      scenario.await { activeList(it)?.canScrollVertically(1) == true }
      scenario.onActivity { activity ->
        val nav = activity.binding.navView as NavigationBarView
        assertEquals(R.id.navigation_app_list, nav.selectedItemId)
        requireNotNull(activeList(activity)).scrollBy(0, 800)
      }
      scenario.await { activeList(it)?.canScrollVertically(-1) == true }
      scenario.onActivity { activity ->
        val nav = activity.binding.navView as NavigationBarView
        repeat(2) { nav.selectedItemId = R.id.navigation_app_list }
      }
      scenario.await { activeList(it)?.canScrollVertically(-1) == false }
    }
  }

  @Test
  fun samePageIntentInterruptingExitRestoresCheckedItem() {
    val intent = Intent(InstrumentationRegistry.getInstrumentation().targetContext, MainActivity::class.java)
      .setAction(Constants.ACTION_APP_LIST)
    ActivityScenario.launch<MainActivity>(intent).use { scenario ->
      scenario.await { it.supportFragmentManager.fragments.any { page -> page is AppListFragment && page.isResumed } }
      scenario.onActivity { activity ->
        val nav = activity.binding.navView as NavigationBarView
        nav.selectedItemId = R.id.navigation_classify
        assertEquals(R.id.navigation_classify, nav.selectedItemId)
        InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(activity, Intent(activity.intent))
        assertEquals(0, activity.binding.viewpager.currentItem)
        assertEquals(R.id.navigation_app_list, nav.selectedItemId)
        assertEquals(1f, activity.binding.viewpager.alpha, 0f)
      }
    }
  }

  @Test
  fun doubleTapKeepsEmptySearchVisibleDuringRefresh() {
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      scenario.await { it.binding.toolbar.menu.findItem(R.id.search)?.isVisible == true }
      val query = "lc_no_matching_result_7d529"
      scenario.onActivity { activity ->
        val search = activity.binding.toolbar.menu.findItem(R.id.search)
        search.expandActionView()
        (search.actionView as SearchView).setQuery(query, false)
      }
      fun page(activity: MainActivity) = activity.supportFragmentManager.fragments.filterIsInstance<AppListFragment>().single()
      scenario.await { activity ->
        val state = activity.getViewModel<AppListViewModel>().uiState.value as? AppListUiState.Content
        state?.rows?.highlightText == query && state.items.isEmpty() && page(activity).binding.list.isShown
      }
      val refreshed = CountDownLatch(1)
      scenario.onActivity { activity ->
        val coordinator = activity.getViewModel<AppListSyncCoordinator>()
        activity.lifecycleScope.launch {
          coordinator.effect.first { it == AppListSyncCoordinator.Effect.Idle }
          refreshed.countDown()
        }
        val nav = activity.binding.navView as NavigationBarView
        repeat(2) { nav.selectedItemId = R.id.navigation_app_list }
      }
      scenario.onActivity { assertTrue("Refresh hid the empty search result", page(it).binding.list.isShown) }
      assertTrue("Refresh did not finish", refreshed.await(30, TimeUnit.SECONDS))
      scenario.onActivity { activity ->
        assertTrue(page(activity).binding.list.isShown)
        assertEquals(query, activity.getViewModel<AppListViewModel>().searchQuery.value)
      }
    }
  }

  private fun MainActivity.settingsContainer(): SettingsContainerFragment = supportFragmentManager.fragments.filterIsInstance<SettingsContainerFragment>().single()

  private fun MainActivity.currentSettings(): BaseSettingsFragment? = (
    supportFragmentManager.fragments.filterIsInstance<SettingsContainerFragment>().firstOrNull()
      ?.childFragmentManager?.findFragmentById(R.id.settings_content) as? BaseSettingsFragment
    )
    ?.takeIf { it.isResumed }

  private fun ActivityScenario<MainActivity>.await(condition: (MainActivity) -> Boolean) {
    val deadline = SystemClock.uptimeMillis() + 10_000L
    do {
      var ready = false
      onActivity { ready = condition(it) }
      if (ready) return
      SystemClock.sleep(16)
    } while (SystemClock.uptimeMillis() < deadline)
    throw AssertionError("Home screen did not reach the expected state")
  }
}
