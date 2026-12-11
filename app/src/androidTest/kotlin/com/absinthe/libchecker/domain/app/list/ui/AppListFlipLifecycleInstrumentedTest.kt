package com.absinthe.libchecker.domain.app.list.ui

import android.os.SystemClock
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.app.sync.AppListInitializationStore
import com.absinthe.libchecker.domain.app.sync.AppListSyncCoordinator
import com.absinthe.libchecker.domain.app.sync.FeatureScanCoordinator
import com.absinthe.libchecker.domain.home.ui.MainActivity
import com.absinthe.libchecker.utils.extensions.getVersionCode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.androidx.viewmodel.ext.android.getViewModel
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class AppListFlipLifecycleInstrumentedTest {
  @Test
  fun reloadScansInstalledPackagesWithoutAnAppPageSubscriber() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val target = InstrumentationRegistry.getArguments().getString("targetPackage", context.packageName)
    val koin = GlobalContext.get()
    val installed = koin.get<InstalledAppRepository>()
    val store = ViewModelStore()
    try {
      withContext(Dispatchers.Main) {
        // Read real packages, but never clear the device's app database for a reload test.
        val coordinator = AppListSyncCoordinator(
          scans = FeatureScanCoordinator({}, {}, {}),
          items = emptyFlow(),
          changes = emptyFlow(),
          hasItems = { true },
          initialize = { installed.getApplicationList(true).any { it.packageName == target } },
          sync = { error("Reload must not fall back to incremental sync") },
          initialization = object : AppListInitializationStore {
            override val databaseRevision = MutableStateFlow(0L)
            override var hasInitializedList = true
            override val needsHarmonyInitialization = false
            override fun markHarmonyInitialized() = error("Unexpected Harmony initialization")
          },
          observeLoading = koin.get()
        )
        store.put("reload", coordinator)
        coordinator.reloadApps()
        withTimeout(30_000) { coordinator.initProgress.first { it == null } }
        assertTrue("Full scan did not find $target", coordinator.appListInitialized)
      }
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun homeRecreationKeepsTheWriterAndCanRefreshInstalledApps() {
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      lateinit var original: AppListSyncCoordinator
      val ready = CountDownLatch(1)
      scenario.onActivity { activity ->
        original = activity.getViewModel()
        activity.lifecycleScope.launch {
          original.displayItemsFlow.first { it.items.isNotEmpty() }
          ready.countDown()
        }
      }
      assertTrue("No installed app snapshot", ready.await(60, TimeUnit.SECONDS))
      scenario.recreate()
      val refreshed = CountDownLatch(1)
      var failed = false
      scenario.onActivity { activity ->
        val retained = activity.getViewModel<AppListSyncCoordinator>()
        assertSame(original, retained)
        activity.lifecycleScope.launch {
          failed = retained.effect.first {
            it == AppListSyncCoordinator.Effect.Idle || it is AppListSyncCoordinator.Effect.PackageListLoadFailed
          } is AppListSyncCoordinator.Effect.PackageListLoadFailed
          refreshed.countDown()
        }
        retained.requestChange(showLoadingFeedback = true)
      }
      assertTrue("Refresh did not finish after recreation", refreshed.await(60, TimeUnit.SECONDS))
      assertFalse("Package refresh failed", failed)
      val context = InstrumentationRegistry.getInstrumentation().targetContext
      val target = InstrumentationRegistry.getArguments().getString("targetPackage", context.packageName)

      @Suppress("DEPRECATION")
      val installed = context.packageManager.getPackageInfo(target, 0)
      scenario.onActivity {
        val row = checkNotNull(original.latestSnapshot).items.single { it.packageName == target }
        assertEquals(installed.getVersionCode(), row.versionCode)
        assertEquals(installed.lastUpdateTime, row.lastUpdatedTime)
      }
    }
  }

  @Test
  fun recreatingViewReusesStableAdapterWithoutRetainingOldList() {
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()
      scenario.onActivity { activity ->
        val fragment = activity.supportFragmentManager.findFragmentByTag("f0") as AppListFragment
        val adapter = checkNotNull(fragment.binding.list.adapter)
        assertTrue(adapter.hasStableIds())
        repeat(2) {
          val oldList = fragment.binding.list
          activity.supportFragmentManager.beginTransaction().detach(fragment).commitNow()
          assertFalse(fragment.isBindingInitialized())
          assertNull("The destroyed list must release its adapter", oldList.adapter)
          activity.supportFragmentManager.beginTransaction().attach(fragment).commitNow()
          assertTrue(fragment.isBindingInitialized())
          assertSame(adapter, fragment.binding.list.adapter)
          assertTrue(adapter.hasStableIds())
        }
      }
    }
  }

  @Test
  fun queuedFlipIsCancelledWhenViewIsDestroyed() {
    val flip = AppListFragment::class.java.getDeclaredMethod("flip", Int::class.javaPrimitiveType).apply {
      isAccessible = true
    }
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      val deadline = SystemClock.uptimeMillis() + 30_000
      var ready = false
      while (!ready && SystemClock.uptimeMillis() < deadline) {
        SystemClock.sleep(100)
        scenario.onActivity {
          ready = (it.supportFragmentManager.findFragmentByTag("f0") as? AppListFragment)?.isBindingInitialized() == true
        }
      }
      assertTrue("App list must have a live view", ready)
      lateinit var fragment: AppListFragment
      scenario.onActivity {
        fragment = it.supportFragmentManager.findFragmentByTag("f0") as AppListFragment
      }
      lateinit var live: Job
      scenario.onActivity {
        fragment.binding.vfContainer.displayedChild = VF_INIT
        live = flip.invoke(fragment, VF_LIST) as Job
      }
      InstrumentationRegistry.getInstrumentation().waitForIdleSync()
      scenario.onActivity {
        assertTrue("A flip for the live view must finish", live.isCompleted)
        assertFalse(live.isCancelled)
        assertEquals(VF_LIST, fragment.binding.vfContainer.displayedChild)
        val pending = flip.invoke(fragment, VF_INIT) as Job
        try {
          assertFalse("The flip must still be queued", pending.isCompleted)
          it.supportFragmentManager.beginTransaction().detach(fragment).commitNow()
          assertFalse(fragment.isBindingInitialized())
          assertTrue("Destroying the view must cancel its queued flip", pending.isCancelled)
        } finally {
          pending.cancel()
        }
        val late = flip.invoke(fragment, VF_LIST) as? Job
        try {
          assertNull("A late flip must not launch without a view", late)
        } finally {
          late?.cancel()
        }
      }
    }
  }
}
