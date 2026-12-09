package com.absinthe.libchecker.domain.home

import android.os.SystemClock
import android.view.View
import androidx.appcompat.widget.SearchView
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.absinthe.libchecker.R
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.AppDetailActivity
import com.absinthe.libchecker.domain.app.list.ui.AppListFragment
import com.absinthe.libchecker.domain.app.list.ui.adapter.AppAdapter
import com.absinthe.libchecker.domain.app.sync.AppListSyncCoordinator
import com.absinthe.libchecker.domain.home.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.androidx.viewmodel.ext.android.getViewModel

class HomeSearchJourneyTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()

  @Test
  fun searchOpensMatchingDetailAndBackRestoresResult() {
    val target = instrumentation.targetContext.packageName
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      awaitInitialList(target)
      scenario.onActivity { home ->
        val search = home.binding.toolbar.menu.findItem(R.id.search)
        assertTrue(search.expandActionView())
        (search.actionView as SearchView).apply {
          setQuery(target, false)
          clearFocus()
        }
      }
      await("Search did not display $target") { matchingRow(target) != null }
      var top = 0
      scenario.onActivity {
        val row = requireNotNull(matchingRow(target))
        top = row.top - requireNotNull(it.appList()).paddingTop
        assertTrue(row.performClick())
      }
      await("Detail did not load $target") {
        val detail = resumed<AppDetailActivity>() ?: return@await false
        val model = ViewModelProvider(detail)[DetailViewModel::class.java]
        model.isPackageInfoAvailable() && model.packageName() == target &&
          detail.findViewById<View>(R.id.details_title)?.isShown == true
      }
      instrumentation.runOnMainSync {
        requireNotNull(resumed<AppDetailActivity>()).onBackPressedDispatcher.onBackPressed()
      }
      await("Back did not restore the filtered app row") { matchingRow(target) != null }
      scenario.onActivity { home ->
        val offset = requireNotNull(matchingRow(target)).top - requireNotNull(home.appList()).paddingTop
        assertEquals("Row offset relative to list content", top, offset)
      }
    }
  }

  private fun awaitInitialList(target: String) {
    val deadline = SystemClock.uptimeMillis() + 300_000
    var lastAdvance = SystemClock.uptimeMillis()
    var highestProgress = -1
    var status = ""
    do {
      var ready = false
      instrumentation.runOnMainSync {
        val home = resumed<MainActivity>()
        val progress = home?.getViewModel<AppListSyncCoordinator>()?.initProgress?.value
        if (progress != null && progress > highestProgress) {
          highestProgress = progress
          lastAdvance = SystemClock.uptimeMillis()
        }
        val adapter = home?.appList()?.adapter as? AppAdapter
        val searchVisible = home?.binding?.toolbar?.menu?.findItem(R.id.search)?.isVisible == true
        ready = searchVisible && adapter?.data?.any { it.packageName == target } == true
        status = "resumed=${home != null}, progress=$progress, rows=${adapter?.itemCount}, searchVisible=$searchVisible"
      }
      if (ready) return
      SystemClock.sleep(200)
      val now = SystemClock.uptimeMillis()
    } while (now < deadline && now - lastAdvance < 60_000)
    throw AssertionError("Initial scan did not display $target ($status, highestProgress=$highestProgress)")
  }

  private fun MainActivity.appList() = supportFragmentManager.fragments
    .filterIsInstance<AppListFragment>().singleOrNull { it.isResumed }?.binding?.list

  private fun matchingRow(target: String): View? {
    val home = resumed<MainActivity>() ?: return null
    val search = home.binding.toolbar.menu.findItem(R.id.search) ?: return null
    if (!search.isActionViewExpanded || (search.actionView as SearchView).query.toString() != target) return null
    val list = home.appList() ?: return null
    val adapter = list.adapter as? AppAdapter ?: return null
    if (adapter.data.any { !it.packageName.contains(target) } || list.isComputingLayout || list.isAnimating) return null
    val position = adapter.data.indexOfFirst { it.packageName == target }
    if (position < 0 || list.hasPendingAdapterUpdates()) return null
    return list.findViewHolderForAdapterPosition(position)?.itemView?.takeIf { it.isShown }
  }

  private inline fun <reified T> resumed(): T? = ActivityLifecycleMonitorRegistry.getInstance()
    .getActivitiesInStage(Stage.RESUMED).filterIsInstance<T>().singleOrNull()

  private fun await(message: String, condition: () -> Boolean) {
    val deadline = SystemClock.uptimeMillis() + 60_000
    do {
      var ready = false
      instrumentation.runOnMainSync { ready = condition() }
      if (ready) return
      SystemClock.sleep(50)
    } while (SystemClock.uptimeMillis() < deadline)
    throw AssertionError(message)
  }
}
