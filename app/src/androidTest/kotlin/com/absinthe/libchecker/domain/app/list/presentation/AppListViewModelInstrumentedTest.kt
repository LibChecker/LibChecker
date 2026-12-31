package com.absinthe.libchecker.domain.app.list.presentation

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.SystemClock
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.AppListCommands
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.data.app.AndroidAppListPackages
import com.absinthe.libchecker.data.app.LocalAppDataSource
import com.absinthe.libchecker.data.app.LocalInstalledAppRepository
import com.absinthe.libchecker.data.app.LocalPackageChangeObserver
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.export.ExportAppListUseCase.Format
import com.absinthe.libchecker.domain.app.list.ui.AppListFragment
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListItemViewStatesUseCase
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListUpdatePlanUseCase
import com.absinthe.libchecker.domain.app.list.usecase.FilterAppListItemsUseCase
import com.absinthe.libchecker.domain.app.list.usecase.GetAppListContentUseCase
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.app.search.HandleAppListSearchCommandUseCase
import com.absinthe.libchecker.domain.app.sync.AppListSnapshots
import com.absinthe.libchecker.domain.app.sync.SyncAppListChangesUseCase
import com.absinthe.libchecker.domain.home.ui.MainActivity
import com.absinthe.libchecker.ui.adapter.AppAdapter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.androidx.viewmodel.ext.android.getViewModel
import org.koin.core.context.GlobalContext

class AppListViewModelInstrumentedTest {
  @Test
  @Suppress("DEPRECATION")
  fun aSingleDisabledPackageInAThousandRebuildsOnlyItsRowWithoutInstallFeedback() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val koin = GlobalContext.get()
    val settings = object : AppListSettingsRepository by koin.get<AppListSettingsRepository>() {
      override val displayOptions = AdvancedOptions.DEFAULT_OPTIONS
    }
    val inventory = List(1000) {
      val name = "test.app.${it.toString().padStart(3, '0')}"
      LCItem(name, name, "1", 1, 1, 1, false, 0, 0, 35, 0)
    }
    val disabled = mutableSetOf<String>()
    val source = LocalAppDataSource {
      inventory.map { item ->
        PackageInfo().apply {
          packageName = item.packageName
          versionCode = 1
          firstInstallTime = 1
          lastUpdateTime = 1
          applicationInfo = ApplicationInfo().apply {
            packageName = item.packageName
            sourceDir = "/${item.packageName}.apk"
            flags = ApplicationInfo.FLAG_INSTALLED
            enabled = packageName !in disabled
          }
        }
      }
    }
    val installed = LocalInstalledAppRepository(source, LocalPackageChangeObserver(context, source))
    val resolved = mutableListOf<String>()
    val counted = object : InstalledAppRepository by installed {
      override fun getApexPackageNames() = emptySet<String>()
      override fun getApplicationMap(forceUpdate: Boolean): Map<String, PackageInfo> {
        val map = source.getApplicationMap(forceUpdate)
        return object : Map<String, PackageInfo> by map {
          override fun get(key: String): PackageInfo? {
            resolved.add(key)
            return map[key]
          }
        }
      }
    }
    val rows = object : AppListRepository by koin.get<AppListRepository>() {
      override suspend fun getItems() = inventory
      override suspend fun applyFullRefresh(added: List<LCItem>, removed: List<String>, updated: List<LCItem>) {
        error("An enabled-state change must not touch Room")
      }
    }
    val sync = SyncAppListChangesUseCase(counted, rows, koin.get())
    val builder = BuildAppListItemViewStatesUseCase(AndroidAppListPackages(context, counted)::snapshot)
    val content = GetAppListContentUseCase(context.packageName, android.os.Process.is64Bit(), settings, FilterAppListItemsUseCase(), builder)
    withTimeout(30_000) {
      withContext(Dispatchers.Main) {
        val model = AppListViewModel(SavedStateHandle(), { _, _ -> }, content, builder, koin.get(), settings)
        suspend fun render(): AppListUiState.Content {
          model.update(AppListSnapshots.Snapshot(inventory, 0, display = source.displayChanges.value))
          val first = model.uiState.first { it is AppListUiState.Content } as AppListUiState.Content
          model.onRowsDisplayed(first)
          return model.uiState.first { it is AppListUiState.Content && it.preparedCount == inventory.size } as AppListUiState.Content
        }
        var previous = render()
        for (position in listOf(2, 999)) {
          val name = inventory[position].packageName
          resolved.clear()
          disabled.add(name)
          val result = withContext(Dispatchers.IO) { sync(SyncAppListChangesUseCase.Request.RefreshAll) }
          assertEquals(SyncAppListChangesUseCase.Result.NoChanges, result)
          val next = render()
          assertEquals(listOf(name), resolved)
          assertEquals(true, next.rows.itemViewStates.getValue(name).showFrozenBadge)
          val plan = BuildAppListUpdatePlanUseCase()(previous.items, previous.rows, next, 0)
          assertEquals(listOf(position), plan.changedRows)
          assertTrue(plan.replacementPositions.isEmpty())
          assertTrue(plan.removedPositions.isEmpty())
          assertEquals(previous.revision, next.revision)
          previous = next
        }
        // Two invalidations while detached cannot be reconstructed from the last delta alone.
        for (item in disabled.toList()) {
          disabled.remove(item)
          withContext(Dispatchers.IO) { source.getApplicationList(true) }
        }
        val restored = render()
        assertTrue(restored.rows.itemViewStates.values.none { it.showFrozenBadge })
      }
    }
  }

  @Test
  fun bothCollectorsReceiveTheSameDisplayChange() = runBlocking {
    val settings = GlobalContext.get().get<AppListSettingsRepository>()
    val original = settings.displayOptions
    val model = with(GlobalContext.get()) {
      AppListViewModel(SavedStateHandle(), { _, _ -> }, get(), get(), get(), settings)
    }
    val flag = AdvancedOptions.SHOW_SYSTEM_APPS
    try {
      withTimeout(5000) {
        val first = async(start = CoroutineStart.UNDISPATCHED) { model.appListDisplayOptionsChanges.first() }
        val second = async(start = CoroutineStart.UNDISPATCHED) { model.appListDisplayOptionsChanges.first() }
        settings.setDisplayOptions(original xor flag)
        assertEquals(flag, first.await())
        assertEquals(flag, second.await())
      }
    } finally {
      settings.setDisplayOptions(original)
    }
  }

  @Test
  fun restoredCommandDoesNotReplayAndPendingExportIsConsumedOnce() {
    val exports = LinkedBlockingQueue<Pair<Uri, Format>>()
    fun model(state: SavedStateHandle) = with(GlobalContext.get()) {
      AppListViewModel(state, { uri, format -> exports.add(Uri.parse(uri) to format) }, get(), get(), get(), get())
    }

    val destination = Uri.parse("content://test/output")
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
      val saved = SavedStateHandle()
      val first = model(saved)
      first.permissionCheckPending = true
      val query = AppListCommands.COMMAND_DUMP_APPS_INFO_MD
      assertTrue(first.onSearchQueryChanged(query) is HandleAppListSearchCommandUseCase.Result.DumpAppsInfo)

      val restored = model(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
      assertTrue(restored.permissionCheckPending)
      assertEquals(query, restored.searchQuery.value)
      assertNull(restored.onSearchQueryChanged(query))
      restored.onExportDestination(destination.toString())
      restored.onExportDestination(Uri.EMPTY.toString())
      restored.onSearchQueryChanged(AppListCommands.COMMAND_DUMP_APPS_INFO_TXT)
      restored.onExportDestination(null)
      restored.onExportDestination(Uri.EMPTY.toString())
    }
    assertEquals(destination to Format.Markdown, exports.poll(5, TimeUnit.SECONDS))
    assertNull(exports.poll(250, TimeUnit.MILLISECONDS))
  }

  private fun ActivityScenario<MainActivity>.awaitList(condition: (MainActivity, AppAdapter) -> Boolean) {
    val deadline = SystemClock.uptimeMillis() + 30_000
    while (SystemClock.uptimeMillis() < deadline) {
      var ready = false
      onActivity { activity ->
        val fragment = activity.supportFragmentManager.findFragmentByTag("f0") as? AppListFragment
        val adapter = fragment?.takeIf { it.isBindingInitialized() }?.binding?.list?.adapter as? AppAdapter
        if (adapter != null) ready = condition(activity, adapter)
      }
      if (ready) return
      SystemClock.sleep(50)
    }
    onActivity { activity ->
      val state = activity.getViewModel<AppListViewModel>().uiState.value
      val fragment = activity.supportFragmentManager.findFragmentByTag("f0") as? AppListFragment
      val adapter = fragment?.binding?.list?.adapter as? AppAdapter
      val content = state as? AppListUiState.Content
      error(
        "App list timed out: $state, prepared=${content?.preparedCount}/${content?.items?.size}, " +
          "adapter=${adapter?.itemCount}, applied=${adapter?.renderState === content?.rows}"
      )
    }
  }

  @Test
  fun onlyTheDisplayedGenerationCompletesDeferredRows() {
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      lateinit var snapshot: AppListSnapshots.Snapshot
      scenario.awaitList { _, adapter ->
        snapshot = AppListSnapshots.Snapshot(adapter.data.toList(), 1L)
        snapshot.items.isNotEmpty()
      }
      org.junit.Assume.assumeTrue(snapshot.items.size > 32)
      runBlocking {
        withTimeout(30_000) {
          withContext(Dispatchers.Main) {
            val model = with(GlobalContext.get()) {
              AppListViewModel(SavedStateHandle(), { _, _ -> }, get(), get(), get(), get())
            }
            suspend fun content(revision: Long) = model.uiState.first {
              it is AppListUiState.Content && it.revision == revision
            } as AppListUiState.Content

            model.update(snapshot)
            val stale = content(1)
            model.update(snapshot.copy(revision = 2))
            val first = content(2)
            assertEquals(32, first.preparedCount)
            model.onRowsDisplayed(stale)
            model.onRowsDisplayed(first)
            val complete = model.uiState.first { it !== first } as AppListUiState.Content
            assertEquals(first.generation, complete.generation)
            assertSame(first.items, complete.items)
            assertEquals(first.items.size, complete.preparedCount)
            assertTrue(complete.items.all { it.packageName in complete.rows.itemViewStates })
          }
        }
      }
    }
  }

  @Test
  fun searchRestoresTheQueryAndFilteredRowsAfterRecreation() {
    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      scenario.awaitList { activity, adapter ->
        val state = activity.getViewModel<AppListViewModel>().uiState.value as? AppListUiState.Content
        state != null && state.items.isNotEmpty() && state.preparedCount == state.items.size &&
          adapter.renderState === state.rows && activity.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.search)?.isVisible == true
      }
      lateinit var query: String
      scenario.onActivity { activity ->
        val fragment = activity.supportFragmentManager.findFragmentByTag("f0") as AppListFragment
        val rows = (fragment.binding.list.adapter as AppAdapter).data
        val target = InstrumentationRegistry.getArguments().getString("searchPackage")
        query = target ?: rows.first().packageName
        assertTrue("Package must be visible before filtering: $query", rows.any { it.packageName == query })
        val item = activity.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.search)
        item.expandActionView()
        (item.actionView as SearchView).setQuery(query, false)
      }
      fun matches(activity: MainActivity, adapter: AppAdapter): Boolean {
        val item = activity.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.search) ?: return false
        return item.isActionViewExpanded && (item.actionView as? SearchView)?.query?.toString() == query &&
          activity.getViewModel<AppListViewModel>().searchQuery.value == query &&
          adapter.data.any { it.packageName == query } &&
          adapter.data.all { it.packageName.contains(query, true) || it.label.contains(query, true) }
      }
      scenario.awaitList(::matches)
      scenario.recreate()
      scenario.awaitList(::matches)

      scenario.onActivity { activity ->
        val item = activity.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.search)
        (item.actionView as SearchView).setQuery("", false)
      }
      scenario.recreate()
      scenario.awaitList { activity, adapter ->
        val item = activity.findViewById<Toolbar>(R.id.toolbar).menu.findItem(R.id.search)
        item?.isActionViewExpanded == true && (item.actionView as SearchView).query.isEmpty() &&
          adapter.data.isNotEmpty() && adapter.highlightText.isEmpty()
      }
    }
  }
}
