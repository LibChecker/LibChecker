package com.absinthe.libchecker.domain.statistics.reference.ui

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import androidx.lifecycle.ViewModelStore
import androidx.room3.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.annotation.ACTION
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.data.app.LocalAppListRepository
import com.absinthe.libchecker.database.LCDatabase
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_REFERENCE_ORIGIN
import com.absinthe.libchecker.domain.app.list.model.AppListRenderState
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListItemViewStatesUseCase
import com.absinthe.libchecker.domain.app.list.usecase.GetAppListPackageStatesUseCase
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceAppsViewModel
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceAppsViewModel.Query
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceAppsViewModel.State
import com.absinthe.libchecker.domain.statistics.reference.presentation.NativeLibraryCompanionsViewModel
import com.absinthe.libchecker.domain.statistics.reference.repository.LibReferenceSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.usecase.ComputeLibReferenceUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetLibReferenceAppsUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetNativeLibraryCompanionsUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.ObserveNativeReferenceAppsUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.ResolveNativeReferenceItemsUseCase
import com.absinthe.libchecker.utils.extensions.getVersionCode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.androidx.viewmodel.ext.android.getViewModel
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class LibReferenceAppsInstrumentedTest {
  private val instrumentation = InstrumentationRegistry.getInstrumentation()
  private val context = instrumentation.targetContext

  @Suppress("DEPRECATION")
  private fun LCItem.info(matched: Boolean) = PackageInfo().also { info ->
    info.packageName = packageName
    info.versionCode = versionCode.toInt()
    info.firstInstallTime = installedTime
    info.lastUpdateTime = lastUpdatedTime
    info.applicationInfo = ApplicationInfo().also { it.packageName = packageName }
    info.providers = if (matched) arrayOf(ProviderInfo().apply { name = "sample.Provider" }) else emptyArray()
  }

  private suspend fun ViewModelStore.liveModel(
    items: MutableStateFlow<List<LCItem>>,
    packages: InstalledAppRepository,
    showSystem: MutableStateFlow<Boolean>
  ): LibReferenceAppsViewModel = withContext(Dispatchers.Main) {
    val koin = GlobalContext.get()
    val repo = object : AppListRepository by koin.get<AppListRepository>() {
      override val items = items
    }
    val settings = object : LibReferenceSettingsRepository by koin.get<LibReferenceSettingsRepository>() {
      override val showSystemAppsValues = showSystem
      override val showSystemApps get() = showSystem.value
    }
    val builder = BuildAppListItemViewStatesUseCase(context, GetAppListPackageStatesUseCase(packages), packages)
    LibReferenceAppsViewModel(repo, GetLibReferenceAppsUseCase(packages, koin.get()), builder, settings, koin.get(), koin.get()).also { put("apps", it) }
  }

  @Test
  fun liveMembershipSurvivesFeatureBatchesButNotReopeningTheSameReference() = runBlocking {
    val koin = GlobalContext.get()
    val items = MutableStateFlow(List(1000) { LCItem("ref.$it", "App", "1", 1, 1, 1, false, 0, -1, 35, 0) })
    val reads = AtomicInteger()
    val started = CompletableDeferred<Unit>()
    val resume = CountDownLatch(1)
    val packages = object : InstalledAppRepository by koin.get<InstalledAppRepository>() {
      override val applicationRevision = MutableStateFlow(0L)

      override fun getApplicationMap(forceUpdate: Boolean) = items.value.filterIndexed { index, _ -> index % 32 == 0 }
        .associate { it.packageName to it.info(true) }

      override fun getApexPackageNames() = emptySet<String>()

      override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo {
        assertEquals(PackageManager.GET_PROVIDERS, flags)
        if (reads.incrementAndGet() == 1020) {
          started.complete(Unit)
          assertTrue(resume.await(10, TimeUnit.SECONDS))
        }
        val index = packageName.substringAfter('.').toInt()
        return items.value[index].info(index % 32 == 0)
      }
    }
    val store = ViewModelStore()
    try {
      withTimeout(30_000) {
        val model = store.liveModel(items, packages, MutableStateFlow(true))
        val query = Query("sample.Provider", PROVIDER, null, null)
        val fullReads = AtomicInteger()
        val uncached = GetLibReferenceAppsUseCase(
          object : InstalledAppRepository by packages {
            override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo {
              fullReads.incrementAndGet()
              val index = packageName.substringAfter('.').toInt()
              return items.value[index].info(index % 32 == 0)
            }
          },
          koin.get()
        )
        suspend fun fullScan() = uncached(GetLibReferenceAppsUseCase.Request(items.value, query.name, query.type, true)).items
        val ready = model.uiState.filterIsInstance<State.Ready>()
        model.open(query)
        val initial = ready.first().apps.items
        assertEquals(32, initial.size)
        assertEquals(fullScan(), initial)
        assertEquals(1000, reads.get())
        for (start in items.value.indices step 32) {
          items.value = items.value.mapIndexed { index, item ->
            if (index in start until start + 32) item.copy(features = 1) else item
          }
          val result = ready.first { it.apps.items[start / 32].features == 1 }
          assertEquals(fullScan(), result.apps.items)
          assertEquals(1000, reads.get())
        }
        assertEquals(33_000, fullReads.get())
        instrumentation.sendStatus(
          0,
          android.os.Bundle().apply {
            putString("stream", "Reference lookups: uncached=${fullReads.get()} incremental=${reads.get()}\n")
          }
        )
        val reopened = Query(query.name, query.type, query.label, null)
        model.open(reopened)
        started.await()
        // A feature update arriving in the middle of the new scan must not cancel it.
        items.value = items.value.map { it.copy(features = 2) }
        resume.countDown()
        ready.first { it.query === reopened && it.apps.items.all { item -> item.features == 2 } }
        assertEquals(2000, reads.get())
      }
    } finally {
      resume.countDown()
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun liveMembershipRetriesFailedReadsAndInvalidatesOnInstallationAndFilterChanges() = runBlocking {
    val koin = GlobalContext.get()
    val app = LCItem("ref.app", "App", "1", 1, 1, 1, false, 0, -1, 35, 0)
    val system = app.copy(packageName = "ref.system", isSystem = true)
    val items = MutableStateFlow(listOf(app, system))
    val showSystem = MutableStateFlow(true)
    val reads = AtomicInteger()
    val packages = object : InstalledAppRepository by koin.get<InstalledAppRepository>() {
      override val applicationRevision = MutableStateFlow(0L)

      override fun getApplicationMap(forceUpdate: Boolean) = items.value.associate { it.packageName to it.info(true) }

      override fun getApexPackageNames() = emptySet<String>()

      override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo? {
        val read = reads.incrementAndGet()
        if (read == 1) return null
        if (read == 3) throw IllegalStateException("Package manager unavailable")
        val item = items.value.single { it.packageName == packageName }
        return item.info(applicationRevision.value == 0L && item.installedTime == 1L)
      }
    }
    withTimeout(10_000) {
      val store = ViewModelStore()
      val model = store.liveModel(items, packages, showSystem)
      val results = model.uiState.filterIsInstance<State.Ready>().produceIn(this)
      try {
        model.open(Query("sample.Provider", PROVIDER, null, null))
        assertEquals(listOf(system), results.receive().apps.items)
        items.value = listOf(app.copy(features = 1), system)
        assertEquals(listOf(system), results.receive().apps.items)
        items.value = listOf(app.copy(features = 2), system)
        assertEquals(items.value, results.receive().apps.items)
        assertEquals(4, reads.get())
        items.value = listOf(app.copy(installedTime = 2), system)
        assertEquals(listOf(system), results.receive().apps.items)
        assertEquals(5, reads.get())
        packages.applicationRevision.value++
        assertTrue(results.receive().apps.items.isEmpty())
        assertEquals(7, reads.get())
        showSystem.value = false
        assertTrue(results.receive().apps.items.isEmpty())
        assertEquals(8, reads.get())
      } finally {
        results.cancel()
        withContext(Dispatchers.Main) { store.clear() }
      }
    }
  }

  @Test
  fun liveMembershipWaitsForRoomToMatchTheInstalledVersion() = runBlocking {
    val old = LCItem("ref.app", "App", "1", 1, 1, 1, false, 0, -1, 35, 0)
    val updated = old.copy(versionName = "2", versionCode = 2, lastUpdatedTime = 2)
    val items = MutableStateFlow(listOf(old))
    val installed = MutableStateFlow(old.info(false))
    val reads = AtomicInteger()
    val packages = object : InstalledAppRepository by GlobalContext.get().get<InstalledAppRepository>() {
      override val applicationRevision = MutableStateFlow(0L)

      override fun getApplicationMap(forceUpdate: Boolean) = mapOf(old.packageName to installed.value)

      override fun getApexPackageNames() = emptySet<String>()

      override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo {
        assertEquals(PackageManager.GET_PROVIDERS, flags)
        reads.incrementAndGet()
        return installed.value
      }
    }
    withTimeout(10_000) {
      val store = ViewModelStore()
      val model = store.liveModel(items, packages, MutableStateFlow(true))
      val results = model.uiState.filterIsInstance<State.Ready>().produceIn(this)
      try {
        model.open(Query("sample.Provider", PROVIDER, null, null))
        assertTrue(results.receive().apps.items.isEmpty())

        // The installation revision advances before the new row is committed.
        installed.value = updated.info(true)
        packages.applicationRevision.value++
        val pending = results.receive()
        assertEquals("v2 provider must not appear on v1", emptyList<LCItem>(), pending.apps.items)
        assertTrue(pending.rows.itemViewStates.isEmpty())
        items.value = listOf(old.copy(features = 1))
        assertTrue(results.receive().apps.items.isEmpty())
        assertEquals(3, reads.get())

        items.value = listOf(updated)
        val ready = results.receive()
        assertEquals(listOf(updated), ready.apps.items)
        assertEquals(setOf(updated.packageName), ready.rows.itemViewStates.keys)
        assertEquals(4, reads.get())

        // Conversely, a new row cannot inherit a positive answer from an older installation.
        val latest = updated.copy(lastUpdatedTime = 3)
        items.value = listOf(latest)
        assertTrue(results.receive().apps.items.isEmpty())
        installed.value = latest.info(true).apply { applicationInfo = null }
        items.value = listOf(latest.copy(features = 1))
        assertTrue(results.receive().apps.items.isEmpty())
        installed.value = latest.info(true)
        items.value = listOf(latest.copy(features = 2))
        assertEquals(items.value, results.receive().apps.items)
        assertEquals(7, reads.get())
      } finally {
        results.cancel()
        withContext(Dispatchers.Main) { store.clear() }
      }
    }
  }

  @Test
  fun liveScanDiscardsSupersededInstallationsButKeepsFeatureBatches() = runBlocking {
    val koin = GlobalContext.get()
    val old = LCItem("ref.app", "App", "1", 1, 1, 1, false, 0, -1, 35, 0)
    val features = old.copy(features = 1)
    for (next in listOf(features, old.copy(lastUpdatedTime = 2))) {
      val reading = CompletableDeferred<Unit>()
      val emitted = CountDownLatch(1)
      val items = flow {
        emit(listOf(old))
        reading.await()
        emit(listOf(next))
        emitted.countDown()
      }
      val reads = AtomicInteger()
      val packages = object : InstalledAppRepository by koin.get<InstalledAppRepository>() {
        override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo {
          if (reads.incrementAndGet() == 1) {
            reading.complete(Unit)
            assertTrue(emitted.await(10, TimeUnit.SECONDS))
            return old.info(true)
          }
          return next.info(false)
        }
      }
      val results = withTimeout(15_000) {
        GetLibReferenceAppsUseCase(packages, koin.get()).observe(items, "sample.Provider", PROVIDER, true)
          .flowOn(Dispatchers.IO).toList()
      }
      if (next == features) {
        assertEquals(listOf(listOf(old), listOf(features)), results.map { it.items })
        assertEquals(1, reads.get())
      } else {
        assertTrue(results.single().items.isEmpty())
        assertEquals(2, reads.get())
      }
    }
  }

  @Test
  fun liveActionTargetsRequireTheMatchingInstallation() = runBlocking {
    val koin = GlobalContext.get()
    val info = checkNotNull(koin.get<InstalledAppRepository>().getPackageInfo(context.packageName))
    val current = LCItem(info.packageName, "App", "1", info.getVersionCode(), info.firstInstallTime, info.lastUpdateTime, false, 0, -1, 35, 0)
    val stale = current.copy(installedTime = current.installedTime - 1)
    val getApps = koin.get<GetLibReferenceAppsUseCase>()
    val request = GetLibReferenceAppsUseCase.Request(listOf(stale), Intent.ACTION_MAIN, ACTION, true)
    val pending = getApps(request)
    assertTrue(pending.items.isEmpty())
    assertTrue(pending.actionTargets.isEmpty())
    val matched = getApps(request.copy(items = listOf(current)))
    assertEquals(listOf(current), matched.items)
    assertEquals(ACTIVITY, matched.actionTargets.getValue(info.packageName).type)
    val known = getApps(request.copy(knownMatches = true))
    assertEquals(listOf(stale), known.items)
    assertEquals(matched.actionTargets, known.actionTargets)
  }

  @Test
  fun changingInstallationOrSystemFilterWhileBuildingRowsDiscardsOldResults() = runBlocking {
    for (changeFilter in listOf(false, true)) {
      val app = LCItem("ref.app", "App", "1", 1, 1, 1, false, 0, -1, 35, 0)
      val system = app.copy(packageName = "ref.system", isSystem = true)
      val items = MutableStateFlow(listOf(app, system))
      val showSystem = MutableStateFlow(true)
      val building = CompletableDeferred<Unit>()
      val resume = CountDownLatch(1)
      val rescanning = CompletableDeferred<Unit>()
      val finishScan = CountDownLatch(1)
      val reads = AtomicInteger()
      val packages = object : InstalledAppRepository by GlobalContext.get().get<InstalledAppRepository>() {
        override val applicationRevision = MutableStateFlow(0L)

        override fun getApplicationMap(forceUpdate: Boolean): Map<String, PackageInfo> {
          if (building.complete(Unit)) assertTrue(resume.await(10, TimeUnit.SECONDS))
          return items.value.associate { it.packageName to it.info(true) }
        }

        override fun getApexPackageNames() = emptySet<String>()

        override fun getPackageInfo(packageName: String, flags: Int, resolveFrozenArchiveInfo: Boolean): PackageInfo {
          if (reads.incrementAndGet() == 3) {
            rescanning.complete(Unit)
            assertTrue(finishScan.await(10, TimeUnit.SECONDS))
          }
          val item = items.value.single { it.packageName == packageName }
          return item.info(!item.isSystem || applicationRevision.value == 0L)
        }
      }
      val store = ViewModelStore()
      try {
        withTimeout(15_000) {
          val model = store.liveModel(items, packages, showSystem)
          model.open(Query("sample.Provider", PROVIDER, null, null))
          building.await()
          if (changeFilter) showSystem.value = false else packages.applicationRevision.value++
          resume.countDown()
          rescanning.await()
          withContext(Dispatchers.Main) { assertTrue(model.uiState.value is State.Loading) }
          finishScan.countDown()
          val result = model.uiState.filterIsInstance<State.Ready>().first()
          assertEquals(listOf(app), result.apps.items)
          assertEquals(setOf(app.packageName), result.rows.itemViewStates.keys)
        }
      } finally {
        resume.countDown()
        finishScan.countDown()
        withContext(Dispatchers.Main) { store.clear() }
      }
    }
  }

  @Test
  fun companionScanSurvivesRowChangesAndPublishesLatestRows() = runBlocking {
    val koin = GlobalContext.get()
    val item = LCItem("ref.app", "App", "1", 1, 1, 1, false, 0, -1, 35, 0)
    val info = item.info(true)
    val started = CompletableDeferred<Unit>()
    val resume = CountDownLatch(1)
    val scans = AtomicInteger()
    val labels = AtomicInteger()
    val packages = object : InstalledAppRepository by koin.get<InstalledAppRepository>() {
      override val applicationRevision = MutableStateFlow(0L)
      override fun getApplicationList(forceUpdate: Boolean) = listOf(info)
      override fun getApplicationMap(forceUpdate: Boolean) = mapOf(item.packageName to info)
      override fun getInstalledPackages(flags: Int): List<PackageInfo> {
        if (flags == PackageManager.GET_SERVICES && scans.incrementAndGet() == 1) {
          started.complete(Unit)
          check(resume.await(10, TimeUnit.SECONDS))
        }
        return listOf(info)
      }
    }
    val catalog = object : RuleCatalog by koin.get<RuleCatalog>() {
      override suspend fun getReferenceRule(name: String, type: Int, onIncomplete: () -> Unit): RuleInfo? {
        labels.incrementAndGet()
        return null
      }
    }
    val rules = object : RuleSettingsRepository by koin.get<RuleSettingsRepository>() {
      override val activeRuleVersion = MutableStateFlow<Int?>(1)
      override val ruleLanguage = MutableStateFlow("en")
    }
    val settings = koin.get<LibReferenceSettingsRepository>()
    val scanner = GetNativeLibraryCompanionsUseCase(packages, ComputeLibReferenceUseCase(packages, catalog), catalog)
    val request = GetNativeLibraryCompanionsUseCase.Request("sample.so", settings.showSystemApps)
    val inputs = ObserveNativeReferenceAppsUseCase.Inputs(0, settings.showSystemApps, 1)
    val query = Query(request.libraryName, NATIVE, null, null)
    val first = scanner.membership(request) { _, _ -> true }
    fun snapshot(row: LCItem, members: GetNativeLibraryCompanionsUseCase.Membership = first): State.Ready {
      val rows = listOf(row)
      val native = ObserveNativeReferenceAppsUseCase.Snapshot(inputs, members, rows)
      return State.Ready(query, GetLibReferenceAppsUseCase.Result(rows, emptyMap()), AppListRenderState(), null, native)
    }
    val host = MutableStateFlow<State?>(snapshot(item))
    val store = ViewModelStore()
    try {
      withTimeout(15_000) {
        val model = withContext(Dispatchers.Main) {
          NativeLibraryCompanionsViewModel(scanner, koin.get(), koin.get(), koin.get(), settings, rules).also {
            store.put("sheet", it)
            it.open(query.name, host)
          }
        }
        val ready = model.uiState.filterIsInstance<NativeLibraryCompanionsViewModel.State.Ready>()
        started.await()
        withContext(Dispatchers.Main) { host.value = snapshot(item.copy(features = 42)) }
        instrumentation.waitForIdleSync()
        resume.countDown()
        val result = ready.first { it.libraryItems.single().features == 42 }
        assertEquals(1, scans.get())
        host.value = snapshot(item.copy(label = "Renamed"))
        assertSame(result.result, ready.first { it.libraryItems.single().label == "Renamed" }.result)
        assertEquals(1, labels.get())

        val replacement = scanner.membership(request) { _, _ -> true }
        host.value = snapshot(item, replacement)
        ready.first { it.result.membership === replacement }
        assertEquals(2, scans.get())
      }
    } finally {
      resume.countDown()
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun replacingLiveQueryWithPackageListReleasesBothSubscriptionsAndKeepsProviderTarget() = runBlocking {
    val items = MutableStateFlow(emptyList<LCItem>())
    val store = ViewModelStore()
    try {
      withTimeout(15_000) {
        withContext(Dispatchers.Main) {
          val repo = object : AppListRepository by GlobalContext.get().get<AppListRepository>() {
            override val items = items
            override suspend fun getItemsByPackageNames(names: Set<String>) = items.value.filter { it.packageName in names }
          }
          // The native source now owns membership independently of Room. Keep both
          // inputs deterministic: an unavailable APK must still allow a retry.
          val packages = object : InstalledAppRepository by GlobalContext.get().get<InstalledAppRepository>() {
            override val applicationRevision = MutableStateFlow(0L)
            override fun getApplicationList(forceUpdate: Boolean) = listOf(
              PackageInfo().apply {
                packageName = "test.unreadable"
                applicationInfo = ApplicationInfo().apply {
                  enabled = true
                  sourceDir = "/data/local/tmp/libchecker-reference-missing.apk"
                }
              }
            )
          }
          val model = with(GlobalContext.get()) {
            val scanner = GetNativeLibraryCompanionsUseCase(packages, ComputeLibReferenceUseCase(packages, get()), get())
            val native = ObserveNativeReferenceAppsUseCase(scanner, ResolveNativeReferenceItemsUseCase(packages, get()), get(), get())
            LibReferenceAppsViewModel(repo, GetLibReferenceAppsUseCase(packages, get()), get(), get(), get(), native)
          }
          store.put("apps", model)
          model.open(Query("old.so", NATIVE, null, null))
          val ready = model.uiState.filterIsInstance<State.Ready>()
          val initial = ready.first()
          assertTrue(initial.apps.items.isEmpty())
          assertEquals(setOf("test.unreadable"), initial.native?.membership?.unknown)
          assertTrue(initial.native?.membership?.canInspect == true)
          assertEquals(1, items.subscriptionCount.value)

          val name = context.packageName
          items.value = listOf(LCItem(name, "App", "1", 1, 1, 1, false, 0, -1, 35, 0))
          val query = Query("authority", PROVIDER, null, listOf("$name|example.Provider"))
          model.open(query)
          val result = ready.first { it.query === query }
          items.subscriptionCount.first { it == 0 }
          assertEquals(name, result.apps.items.single().packageName)
          assertEquals("example.Provider" to PROVIDER, result.target(name))
          items.value = emptyList()
          assertSame(result, ready.first())
        }
      }
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun knownPackagesReadOnlyMatchesAndPreserveInventoryOrderAcrossBatches() = runBlocking {
    val db = Room.inMemoryDatabaseBuilder(context, LCDatabase::class.java).build()
    try {
      val dao = db.lcDao()
      val inventory = (0 until 2000).map { i ->
        val label = listOf("shared", "应用", "😀", "\uE000")[i % 4]
        LCItem("test.ref.$i", label, "1", 1, 1, 1, i % 7 == 1, 0, -1, 35, 0)
      }
      dao.insert(inventory)
      val local = LocalAppListRepository(dao)
      for (size in listOf(0, 5, 1001)) {
        val names = inventory.take(size).asReversed().map { it.packageName }
        val packages = (names + names.take(1) + if (size > 0) listOf("missing") else emptyList()).map { "$it|provider.$it" }
        val query = Query("authority", PROVIDER, null, packages)
        var expected: List<LCItem>? = null
        for (legacy in listOf(true, false)) {
          var rowsRead = -1
          val repo = object : AppListRepository by local {
            override suspend fun getItemsByPackageNames(names: Set<String>): List<LCItem> {
              val rows = if (legacy) local.items.first() else local.getItemsByPackageNames(names)
              rowsRead = rows.size
              return if (legacy) rows.filter { it.packageName in names } else rows
            }
          }
          val store = ViewModelStore()
          try {
            withContext(Dispatchers.Main) {
              val model = with(GlobalContext.get()) { LibReferenceAppsViewModel(repo, get(), get(), get(), get(), get()) }
              store.put("apps", model)
              val start = android.os.SystemClock.elapsedRealtimeNanos()
              model.open(query)
              val ready = withTimeout(30_000) { model.uiState.filterIsInstance<State.Ready>().first() }
              val elapsed = (android.os.SystemClock.elapsedRealtimeNanos() - start) / 1_000_000
              println("REF_READY legacy=$legacy matches=$size rows=$rowsRead elapsedMs=$elapsed")
              assertEquals(if (legacy) 2000 else size, rowsRead)
              if (legacy) expected = ready.apps.items else assertEquals(expected, ready.apps.items)
              assertEquals(size > 0, ready.apps.items.isNotEmpty())
              ready.apps.items.firstOrNull()?.let { assertEquals("provider.${it.packageName}" to PROVIDER, ready.target(it.packageName)) }
            }
          } finally {
            withContext(Dispatchers.Main) { store.clear() }
          }
        }
      }
    } finally {
      db.close()
    }
  }

  @Test
  fun replacementIntentSurvivesRecreationAndReplaysCompletedRows() {
    fun intent(name: String) = Intent(context, LibReferenceActivity::class.java)
      .putExtra(EXTRA_REF_NAME, name)
      .putExtra(EXTRA_REF_LIST, emptyArray<String>())
      .putExtra(EXTRA_REFERENCE_ORIGIN, name)

    ActivityScenario.launch<LibReferenceActivity>(intent("first")).use { scenario ->
      lateinit var model: LibReferenceAppsViewModel
      scenario.onActivity {
        instrumentation.callActivityOnNewIntent(it, intent("second"))
        model = it.getViewModel()
      }
      val result = runBlocking {
        // An unknown native library requires a scan of installed APKs even with an empty hint list.
        withTimeout(60_000) {
          model.uiState.first { it?.query?.name == "second" && it !is State.Loading }
            .also { assertTrue("Replacement reference scan failed", it is State.Ready) }
        }
      }
      scenario.recreate()
      scenario.onActivity {
        assertEquals("second", it.supportActionBar?.subtitle)
        assertEquals("second", it.intent.getStringExtra(EXTRA_REFERENCE_ORIGIN))
        assertSame(it.binding.list, it.binding.vfContainer.currentView)
        assertSame(result, it.getViewModel<LibReferenceAppsViewModel>().uiState.value)
      }
    }
  }
}
