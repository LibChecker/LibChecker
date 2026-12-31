package com.absinthe.libchecker.domain.app.list.presentation

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Build
import android.os.Looper
import androidx.lifecycle.SavedStateHandle
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.data.app.AndroidAppListPackages
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.AndroidAppListIcon
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListItemViewStatesUseCase
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListUpdatePlanUseCase
import com.absinthe.libchecker.domain.app.list.usecase.FilterAppListItemsUseCase
import com.absinthe.libchecker.domain.app.list.usecase.GetAppListContentUseCase
import com.absinthe.libchecker.domain.app.model.PackageInfoFormatter
import com.absinthe.libchecker.domain.app.packageinfo.InstalledPackageState
import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.app.sync.AppListSnapshots
import com.absinthe.libchecker.utils.extensions.PREINSTALLED_TIMESTAMP
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.koin.core.context.GlobalContext

class AppListPreparationInstrumentedTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  private val koin = GlobalContext.get()

  private fun report(message: String) {
    InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply { putString("stream", "List preparation: $message\n") })
  }

  @Test
  fun compileSdkReadsOnlyWhenShown() {
    val info = row("test.app").info()
    var reads = 0
    fun format(options: Int, pkg: PackageInfo? = info, name: String = info.packageName) = PackageInfoFormatter.getBuildVersionsInfo(pkg, name, options) {
      assertSame(info, it)
      reads++
      35
    }.toString()

    val options = AdvancedOptions.DEFAULT_OPTIONS or AdvancedOptions.SHOW_MIN_API
    repeat(1000) {
      assertEquals(", Target: 33,  Min: 24", format(options))
    }
    assertEquals(0, reads)
    val hiddenReads = reads
    val compile = AdvancedOptions.SHOW_COMPILE_API
    assertEquals("", format(compile, null))
    assertEquals(" Compile: ${Build.VERSION.SDK_INT}", format(compile, null, Constants.EXAMPLE_PACKAGE))
    assertEquals(0, reads)
    repeat(1000) {
      assertEquals(", Target: 33,  Min: 24,  Compile: 35", format(options or compile))
    }
    assertEquals(1000, reads)
    report("formats=1000 hiddenReads=$hiddenReads visibleReads=$reads")
  }

  @Test
  fun aThousandRowsPrepareOnlyTheFirstWindowAndCreateEachIconOnce() = runBlocking {
    val inventory = List(1000) { row("test.app.${it.toString().padStart(3, '0')}") }
    val packages = inventory.associate { it.packageName to it.info() }.toMutableMap()
    val installed = CountingInstalled(packages)
    var options = AdvancedOptions.DEFAULT_OPTIONS
    val settings = object : AppListSettingsRepository by koin.get<AppListSettingsRepository>() {
      override val displayOptions get() = options
    }
    val creations = mutableListOf<String>()
    val builder = BuildAppListItemViewStatesUseCase(
      AndroidAppListPackages(context, installed) { name, info ->
        assertNotSame(Looper.getMainLooper(), Looper.myLooper())
        creations += name
        AndroidAppListIcon.create(context, name, info)
      }::snapshot
    )
    val content = GetAppListContentUseCase(context.packageName, android.os.Process.is64Bit(), settings, FilterAppListItemsUseCase(), builder)
    withTimeout(30_000) {
      withContext(Dispatchers.Main) {
        val model = AppListViewModel(SavedStateHandle(), { _, _ -> }, content, builder, koin.get(), settings)
        suspend fun next() = model.uiState.first { it is AppListUiState.Content } as AppListUiState.Content
        suspend fun complete(first: AppListUiState.Content): AppListUiState.Content {
          model.onRowsDisplayed(first)
          return model.uiState.first { it is AppListUiState.Content && it.preparedCount == 1000 } as AppListUiState.Content
        }

        model.update(AppListSnapshots.Snapshot(inventory, 1))
        val first = next()
        val last = inventory.last().packageName
        assertEquals(32, first.preparedCount)
        assertEquals(inventory.subList(32, 36).map { it.packageName }, first.rows.pendingIcons.keys.toList())
        assertEquals(36, creations.size)
        val initialIcons = creations.size
        assertNull(first.rows.iconFor(last))
        val full = complete(first)
        assertEquals(1000, creations.size)
        assertEquals(packages.keys, creations.toSet())
        report("rows=${inventory.size} coldIcons=$initialIcons fullIcons=${creations.size}")
        assertEquals(1, installed.mapReads)
        assertTrue(full.rows.pendingIcons.isEmpty())
        first.rows.pendingIcons.forEach { (name, icon) -> assertSame(icon, full.rows.iconFor(name)) }
        assertSame(packages[last], (full.rows.iconFor(last) as? AndroidAppListIcon)?.packageInfo)
        assertEquals(listOf(999), first.rows.changedRows(first.items, 999..999, full.rows))

        // A replacement with identical Room fields cannot reuse the old installation.
        packages[last] = inventory.last().info()
        model.update(AppListSnapshots.Snapshot(inventory, 2, replacements = mapOf(last to 2L)))
        val changed = next()
        assertNull(changed.rows.iconFor(last))
        val plan = BuildAppListUpdatePlanUseCase()(full.items, full.rows, changed, 1)
        assertEquals(listOf(999), plan.changedRows)
        val replaced = complete(changed)
        assertSame(packages[last], (replaced.rows.iconFor(last) as? AndroidAppListIcon)?.packageInfo)

        // Prepare the visible window, not the top, after a non-scrolling option change.
        creations.clear()
        options = options or AdvancedOptions.SHOW_COMPILE_API
        model.firstVisiblePosition = 100
        model.update(AppListSnapshots.Snapshot(inventory, 2))
        val deep = next()
        assertEquals(inventory.subList(100, 132).map { it.packageName }, deep.rows.itemViewStates.keys.toList())
        assertTrue(deep.rows.itemViewStates.values.all { "Compile:" in it.abiInfo })
        assertEquals(36, creations.size)
        assertSame(replaced.rows.iconFor(last), deep.rows.iconFor(last))
        val completed = complete(deep)
        assertEquals(36, creations.size)
        assertSame(deep.rows.iconFor(last), completed.rows.iconFor(last))
        assertEquals(1000, completed.rows.itemViewStates.size)
        report("anchor=100 prepared=${deep.preparedCount} newIcons=${creations.size}")
        assertEquals(listOf(0), deep.rows.changedRows(inventory, 0..0, completed.rows))
        assertEquals(listOf(999), deep.rows.changedRows(inventory, 999..999, completed.rows))
      }
    }
  }

  @Test
  fun jumpingPastBlockedDeferredRowsPreparesVisibleAndAdjacentRows() = runBlocking {
    val inventory = List(1000) { row("test.app.${it.toString().padStart(3, '0')}") }
    val packages = inventory.associate { it.packageName to it.info() }
    val installed = CountingInstalled(packages)
    val settings = settings(AdvancedOptions.DEFAULT_OPTIONS)
    val blocked = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val creations = AtomicInteger()
    val builder = BuildAppListItemViewStatesUseCase(
      AndroidAppListPackages(context, installed) { name, info ->
        assertNotSame(Looper.getMainLooper(), Looper.myLooper())
        creations.incrementAndGet()
        if (name == inventory[36].packageName) {
          blocked.complete(Unit)
          release.await(15, TimeUnit.SECONDS)
        }
        AndroidAppListIcon.create(context, name, info)
      }::snapshot
    )
    val content = GetAppListContentUseCase(context.packageName, android.os.Process.is64Bit(), settings, FilterAppListItemsUseCase(), builder)
    withTimeout(10_000) {
      withContext(Dispatchers.Main) {
        val model = AppListViewModel(SavedStateHandle(), { _, _ -> }, content, builder, koin.get(), settings)
        model.update(AppListSnapshots.Snapshot(inventory, 1))
        val first = model.uiState.first { it is AppListUiState.Content } as AppListUiState.Content
        try {
          model.onRowsDisplayed(first)
          blocked.await()
          val prepared = model.prepareViewport(first.generation, 800..809)
          val jumped = model.uiState.first { it is AppListUiState.Content && it !== first } as AppListUiState.Content
          assertSame(jumped.rows, prepared)
          assertEquals(first.generation, jumped.generation)
          assertEquals(32 + 18, jumped.preparedCount)
          for (item in inventory.subList(796, 814)) {
            assertSame(packages[item.packageName], (jumped.rows.iconFor(item.packageName) as? AndroidAppListIcon)?.packageInfo)
          }
          assertNull(jumped.rows.iconFor(inventory[500].packageName))
        } finally {
          release.countDown()
        }
        model.uiState.first { it is AppListUiState.Content && it.preparedCount == inventory.size }
        assertEquals(1, installed.mapReads)
        assertEquals(inventory.size, creations.get())
      }
    }
  }

  @Test
  fun blockedNeighborDoesNotDuplicateOrDelayVisibleRows() = runBlocking {
    val inventory = List(100) { row("test.app.${it.toString().padStart(2, '0')}") }
    val packages = inventory.associate { it.packageName to it.info() }
    val installed = CountingInstalled(packages)
    val settings = settings(AdvancedOptions.DEFAULT_OPTIONS)
    val blocked = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val neighborCreations = AtomicInteger()
    val builder = BuildAppListItemViewStatesUseCase(
      AndroidAppListPackages(context, installed) { name, info ->
        if (name == inventory[36].packageName && neighborCreations.incrementAndGet() == 1) {
          blocked.complete(Unit)
          release.await(15, TimeUnit.SECONDS)
        }
        AndroidAppListIcon.create(context, name, info)
      }::snapshot
    )
    val content = GetAppListContentUseCase(context.packageName, android.os.Process.is64Bit(), settings, FilterAppListItemsUseCase(), builder)
    withTimeout(10_000) {
      withContext(Dispatchers.Main) {
        val model = AppListViewModel(SavedStateHandle(), { _, _ -> }, content, builder, koin.get(), settings)
        model.update(AppListSnapshots.Snapshot(inventory, 1))
        val first = model.uiState.first { it is AppListUiState.Content } as AppListUiState.Content
        model.onRowsDisplayed(first)
        blocked.await()
        val viewport = async { model.prepareViewport(first.generation, 40..44) }
        try {
          // The first prefetch neighbor is already in progress. A window must
          // neither wait for that neighbor nor recreate its icon to make progress.
          model.uiState.first { state ->
            state is AppListUiState.Content && (40..44).all { inventory[it].packageName in state.rows.itemViewStates }
          }
          assertEquals(1, neighborCreations.get())
        } finally {
          release.countDown()
        }
        viewport.await()
        val full = model.uiState.first { it is AppListUiState.Content && it.preparedCount == inventory.size } as AppListUiState.Content
        assertEquals(packages.keys, full.rows.itemViewStates.keys)
        assertEquals(1, neighborCreations.get())
      }
    }
  }

  @Test
  fun aSupersededViewportCannotPublishAnOldInstallation() = runBlocking {
    val inventory = List(100) { row("test.app.${it.toString().padStart(2, '0')}") }
    val packages = inventory.associate { it.packageName to it.info() }.toMutableMap()
    val installed = CountingInstalled(packages)
    val settings = settings(AdvancedOptions.DEFAULT_OPTIONS)
    val old = packages.getValue(inventory[80].packageName)
    val blocked = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val builder = BuildAppListItemViewStatesUseCase(
      AndroidAppListPackages(context, installed) { name, info ->
        assertNotSame(Looper.getMainLooper(), Looper.myLooper())
        if (name == inventory[36].packageName || info === old) {
          if (info === old) blocked.complete(Unit)
          release.await(15, TimeUnit.SECONDS)
        }
        AndroidAppListIcon.create(context, name, info)
      }::snapshot
    )
    val content = GetAppListContentUseCase(context.packageName, android.os.Process.is64Bit(), settings, FilterAppListItemsUseCase(), builder)
    withTimeout(10_000) {
      withContext(Dispatchers.Main) {
        val model = AppListViewModel(SavedStateHandle(), { _, _ -> }, content, builder, koin.get(), settings)
        suspend fun next() = model.uiState.first { it is AppListUiState.Content } as AppListUiState.Content
        model.update(AppListSnapshots.Snapshot(inventory, 1))
        val first = next()
        model.onRowsDisplayed(first)
        val stale = async { model.prepareViewport(first.generation, 80..89) }
        try {
          blocked.await()
          packages[old.packageName] = inventory[80].info()
          model.firstVisiblePosition = 80
          model.update(AppListSnapshots.Snapshot(inventory, 2, replacements = mapOf(old.packageName to 2L)))
          val replacement = next()
          release.countDown()
          assertNull(stale.await())
          assertSame(replacement, model.uiState.value)
          assertSame(packages[old.packageName], (replacement.rows.iconFor(old.packageName) as? AndroidAppListIcon)?.packageInfo)
        } finally {
          release.countDown()
        }
      }
    }
  }

  @Test
  fun frameworkFilterUsesOneSnapshotAndOnlyQueriesMissingOrDifferentInstalls() = runBlocking {
    val cutoff = PREINSTALLED_TIMESTAMP
    val inventory = List(200) {
      val name = if (it == 0) "android" else "com.android.app.$it"
      row(name, if (it % 2 == 0) cutoff else cutoff + 1)
    } + row("com.androidx.visible", cutoff)
    val expected = inventory.filterIndexed { index, _ -> index % 2 != 0 || index == 200 }
    val packages = inventory.associate { it.packageName to it.info() }.toMutableMap()
    val installed = CountingInstalled(packages)
    val settings = settings(AdvancedOptions.DEFAULT_OPTIONS and AdvancedOptions.SHOW_SYSTEM_FRAMEWORK_APPS.inv())
    val builder = BuildAppListItemViewStatesUseCase(AndroidAppListPackages(context, installed)::snapshot)
    val content = GetAppListContentUseCase(context.packageName, android.os.Process.is64Bit(), settings, FilterAppListItemsUseCase(), builder)
    suspend fun render() {
      val result = content(GetAppListContentUseCase.Request(inventory, "", inventory.size)) as GetAppListContentUseCase.Result.Content
      assertEquals(expected.toSet(), result.items.toSet())
      assertEquals(expected.size, result.renderState.itemViewStates.size)
    }
    render()
    assertEquals(1, installed.mapReads)
    assertTrue(installed.queries.isEmpty())
    val warmReads = installed.queries.size
    val missing = inventory[1]
    val different = inventory[2]
    packages.remove(missing.packageName)
    packages[different.packageName] = different.copy(installedTime = 5, lastUpdatedTime = cutoff + 1).info()
    installed.fresh = mapOf(missing.packageName to missing.info(), different.packageName to different.info())
    render()
    assertEquals(2, installed.mapReads)
    assertEquals(listOf(missing.packageName, different.packageName), installed.queries)
    report("frameworkTargets=200 singleReads=$warmReads missingOrReplacedReads=${installed.queries.size}")
  }

  private fun settings(options: Int) = object : AppListSettingsRepository by koin.get<AppListSettingsRepository>() {
    override val displayOptions = options
  }

  private class CountingInstalled(
    val packages: Map<String, PackageInfo>
  ) : InstalledAppRepository by GlobalContext.get().get<InstalledAppRepository>() {
    var mapReads = 0
    val queries = mutableListOf<String>()
    var fresh = emptyMap<String, PackageInfo>()

    override fun getApplicationMap(forceUpdate: Boolean): Map<String, PackageInfo> {
      mapReads++
      return packages.toMap()
    }

    override fun getApexPackageNames() = emptySet<String>()
    override fun isPackagePreinstalled(packageName: String): Boolean = error("Unexpected single-package filter: $packageName")
    override fun getPackageState(packageName: String): InstalledPackageState {
      assertNotSame(Looper.getMainLooper(), Looper.myLooper())
      queries += packageName
      return InstalledPackageState(fresh[packageName], false)
    }
  }

  private fun row(name: String, updated: Long = 1) = LCItem(name, name, "1", 1, 1, updated, false, 0, 0, 33, 0)

  @Suppress("DEPRECATION")
  private fun LCItem.info() = PackageInfo().apply {
    packageName = this@info.packageName
    versionCode = 1
    firstInstallTime = installedTime
    lastUpdateTime = lastUpdatedTime
    applicationInfo = ApplicationInfo().apply {
      packageName = this@info.packageName
      sourceDir = "/$packageName.apk"
      minSdkVersion = 24
      targetSdkVersion = 33
      flags = ApplicationInfo.FLAG_INSTALLED
      enabled = true
    }
  }
}
