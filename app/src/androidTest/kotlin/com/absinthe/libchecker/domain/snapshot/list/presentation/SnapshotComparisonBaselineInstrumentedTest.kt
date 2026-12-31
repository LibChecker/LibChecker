package com.absinthe.libchecker.domain.snapshot.list.presentation

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.data.snapshot.ProtoSnapshotArchiveCodec
import com.absinthe.libchecker.database.entity.SnapshotDiffStoringItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import com.absinthe.libchecker.domain.snapshot.SnapshotItemFactory
import com.absinthe.libchecker.domain.snapshot.SnapshotListDisplayOptions
import com.absinthe.libchecker.domain.snapshot.SnapshotRead
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonLists
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotContributionUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotDiffsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemWithInstalledAppUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotListsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotWithInstalledAppsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.comparisonKey
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.snapshotResourceConfiguration
import com.absinthe.libchecker.domain.snapshot.display.SnapshotDashboardCounter
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureBaseline
import com.absinthe.libchecker.domain.snapshot.list.model.CaptureState
import com.absinthe.libchecker.domain.snapshot.list.ui.SnapshotListRenderer
import com.absinthe.libchecker.domain.snapshot.list.ui.adapter.SnapshotAdapter
import com.absinthe.libchecker.domain.snapshot.list.ui.displaySystemProps
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotListUpdatePlanUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotSystemPropDisplayDataUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.DeleteSnapshotTimeStampUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.GetSnapshotPackageIconSourcesUseCase
import com.absinthe.libchecker.domain.snapshot.model.SnapshotTimestampCount
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelectionRepository
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotUpdatedAppItem
import com.absinthe.libchecker.domain.snapshot.timenode.presentation.TimeNodeViewModel
import com.absinthe.libchecker.domain.snapshot.track.usecase.CompareTrackedSnapshotListsUseCase
import com.absinthe.libchecker.utils.OsUtils
import java.io.File
import java.lang.reflect.Proxy
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toSet
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class SnapshotComparisonBaselineInstrumentedTest {
  @Test
  fun previewFollowsReplacementAndReturnsToSelectionAfterDeletion() = runBlocking {
    val fixture = Fixture()
    val model = fixture.viewModel()
    val album = fixture.album()
    val store = ViewModelStore().apply {
      put("snapshot", model)
      put("album", album)
    }
    try {
      assertEquals(1L, awaitComparison(model).timestamp)
      withContext(Dispatchers.Main) { model.preview(2L) }
      val preview = awaitComparison(model)
      assertEquals(2L, preview.timestamp)
      SnapshotWrites.mutate {
        SnapshotDiffCache.mutateInputs { fixture.restoredVersion = 7L }
      }
      val replaced = withTimeout(5_000) {
        model.uiState.first { !it.busy && it.timestamp == 2L && it.dropTarget != preview.dropTarget }
      }
      assertEquals(7L, checkNotNull(replaced.rows).items.single().versionCodeDiff.old)
      album.deleteAndWait(2L)
      withTimeout(5_000) { model.uiState.first { !it.busy && it.timestamp == 1L } }
      assertEquals(1L, model.selectedSnapshotTimestamp)
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun failedSameTimestampPreviewIsNotASuccessfulComparison() = runBlocking {
    val fixture = Fixture()
    val model = fixture.viewModel()
    val store = ViewModelStore().apply { put("snapshot", model) }
    try {
      val previous = awaitComparison(model)
      fixture.failScan = true
      withContext(Dispatchers.Main) { model.preview(previous.timestamp) }
      val failed = awaitComparison(model)
      assertEquals(previous.timestamp, failed.timestamp)
      assertEquals(true, checkNotNull(failed.rows).items.isNotEmpty())
      assertEquals(true, failed.comparisonFailed)
      fixture.failScan = false
      withContext(Dispatchers.Main) { model.refreshSelectedSnapshot() }
      assertEquals(false, awaitComparison(model).comparisonFailed)
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun replacementAtSameTimestampInvalidatesTheDisplayedDeletionTarget() = runBlocking {
    val fixture = Fixture()
    val model = fixture.viewModel()
    val album = fixture.album()
    val store = ViewModelStore().apply {
      put("snapshot", model)
      put("album", album)
    }
    try {
      val old = checkNotNull(awaitComparison(model).dropTarget)
      SnapshotWrites.mutate { }
      val replacement = withTimeout(5000) {
        model.uiState.first { !it.comparing && it.dropTarget != null && it.dropTarget != old }
      }
      assertEquals(old.timestamp, replacement.timestamp)
      withContext(Dispatchers.Main) { album.delete(old) }
      val result = withTimeout(5000) { album.uiState.first { !it.updating } }
      assertEquals(true, result.updateFailed)
      assertEquals(old.timestamp, model.selectedSnapshotTimestamp)
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun delayedDiffOnlyPresentsTheLatestSearchAndDashboard() = runBlocking {
    val model = Fixture().viewModel()
    val store = ViewModelStore().apply { put("snapshot", model) }
    try {
      withContext(Dispatchers.Main) { model.refreshSnapshotTimestamp(1L) }
      awaitComparison(model)
      withTimeout(5_000) {
        withContext(Dispatchers.Main) {
          val pending = CompletableDeferred<Runnable>()
          val host = object : RecyclerView(InstrumentationRegistry.getInstrumentation().targetContext) {
            var defer = false
            override fun isComputingLayout() = defer
            override fun post(action: Runnable) = if (defer) pending.complete(action) else super.post(action)
          }
          val adapter = SnapshotAdapter(GlobalContext.get().get())
          host.adapter = adapter
          val presented = mutableListOf<String>()
          val dashboards = mutableListOf<SnapshotUiState>()
          val done = CompletableDeferred<Unit>()
          val renderer = SnapshotListRenderer(adapter, this, { dashboards.add(it) }) {
            presented.add(it.renderState.highlightText)
            done.complete(Unit)
          }
          host.defer = true
          renderer.render(model.uiState.value)
          val commit = pending.await()
          assertEquals(false, renderer.hasCommitted(model.uiState.value))
          model.updateSnapshotSearchKeyword("no-such-package")
          val filtered = model.uiState.first { it.rows?.renderState?.highlightText == "no-such-package" }
          renderer.render(filtered)
          host.defer = false
          commit.run()
          done.await()
          assertEquals(listOf("no-such-package"), presented)
          assertEquals(listOf(filtered), dashboards)
          assertEquals(true, renderer.hasCommitted(filtered))
          assertEquals(false, renderer.hasCommitted(filtered.copy(comparisonId = filtered.comparisonId + 1)))
          assertEquals(0, adapter.items.size)
          renderer.render(filtered.copy(count = null))
          assertEquals(1, presented.size)
          host.adapter = null
        }
      }
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun switchingAwayAndBackInOneFrameDoesNotLeaveLoadingActive() = runBlocking {
    val model = Fixture().viewModel()
    val store = ViewModelStore().apply { put("snapshot", model) }
    try {
      withTimeout(5000) { model.uiState.first { it.timestamp == 1L && !it.comparing } }
      withContext(Dispatchers.Main) {
        model.refreshSnapshotTimestamp(2L)
        model.refreshSnapshotTimestamp(1L)
      }
      awaitComparison(model)
      assertEquals(1L, model.uiState.value.timestamp)
      assertEquals(1L, model.selectedSnapshotTimestamp)
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun failedCaptureReportsOnceWithoutChangingSelection() = runBlocking {
    val fixture = Fixture()
    val model = fixture.viewModel()
    val store = ViewModelStore().apply { put("snapshot", model) }
    try {
      withTimeout(5000) { model.uiState.first { it.timestamp == 1L && !it.comparing } }
      val blocked = CaptureState.Finished("blocked", null)
      fixture.capture.value = blocked
      assertEquals(SnapshotListViewModel.Failure.Capture(blocked), withTimeout(5000) { model.effect.first() })
      assertEquals(1L, model.selectedSnapshotTimestamp)

      // The same error must not replay after a successful capture while the tab is hidden.
      val stale = blocked.copy(requestId = "stale")
      fixture.capture.value = stale
      withTimeout(5000) { model.uiState.first { it.capture == stale } }
      val success = CaptureState.Finished("success", 1)
      fixture.capture.value = success
      withTimeout(5000) { model.uiState.first { it.capture == success } }
      val next = async(start = CoroutineStart.UNDISPATCHED) { model.effect.first() }
      val unrelated = CaptureState.Finished("unrelated", null)
      fixture.capture.value = unrelated
      assertEquals(SnapshotListViewModel.Failure.Capture(unrelated), withTimeout(5000) { next.await() })
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun failedRefreshCannotOverwriteCaptureFailureWhileThePageIsAway() = runBlocking {
    val fixture = Fixture()
    val model = fixture.viewModel()
    val store = ViewModelStore().apply { put("snapshot", model) }
    try {
      awaitComparison(model)
      val blocked = CaptureState.Finished("blocked", null)
      fixture.failScan = true
      fixture.capture.value = blocked
      withTimeout(5000) { model.uiState.first { it.capture == blocked && !it.comparing } }
      val effects = mutableSetOf<SnapshotListViewModel.Failure>()
      withTimeoutOrNull(5000) { model.effect.take(2).toSet(effects) }
      assertEquals(setOf(SnapshotListViewModel.Failure.Capture(blocked), SnapshotListViewModel.Failure.PackageList), effects)
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun failedCaptureRefreshesPackagesChangedWhileThePageWasAway() = runBlocking {
    val fixture = Fixture()
    val model = fixture.viewModel()
    val store = ViewModelStore().apply { put("snapshot", model) }
    try {
      withTimeout(5000) { model.uiState.first { it.timestamp == 1L && !it.comparing } }
      withContext(Dispatchers.Main) {
        fixture.capture.value = CaptureState.Running("capture", 10)
        fixture.removed = true
        model.handlePackagesChanged(listOf(PackageChangeState.Removed("com.example.baseline")))
        assertEquals(false, model.uiState.value.rows?.items?.single()?.deleted)
        fixture.capture.value = CaptureState.Finished("capture", null)
      }
      val updated = withTimeout(5000) { model.uiState.first { it.rows?.items?.singleOrNull()?.deleted == true && !it.comparing } }
      assertEquals(1L, updated.timestamp)
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun removalDuringComparisonIsAppliedToTheNewBaseline() = runBlocking {
    val fixture = Fixture()
    val model = fixture.viewModel()
    val store = ViewModelStore().apply { put("snapshot", model) }
    withTimeout(5_000) { model.uiState.first { it.timestamp == 1L && !it.comparing } }
    val scansBeforeSwitch = fixture.fullScans
    val writing = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    fixture.beforeCacheWrite = {
      writing.complete(Unit)
      check(release.await(5, TimeUnit.SECONDS))
    }
    try {
      withContext(Dispatchers.Main) { model.refreshSnapshotTimestamp(2L) }
      withTimeout(5_000) { writing.await() }
      fixture.removed = true
      withContext(Dispatchers.Main) { model.handlePackagesChanged(listOf(PackageChangeState.Removed("com.example.baseline"))) }
      release.countDown()
      val result = withTimeout(5_000) {
        model.uiState.first { it.rows?.items?.singleOrNull()?.deleted == true }
      }
      assertEquals(scansBeforeSwitch + 1, fixture.fullScans)
      assertEquals(2L, result.timestamp)
      assertEquals(2L, checkNotNull(result.rows).items.single().versionCodeDiff.old)
    } finally {
      release.countDown()
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun restoredQueryAndRapidEditsPublishOnlyTheMatchingBaselineRows() = runBlocking {
    val saved = SavedStateHandle(mapOf("query" to "no-such-package"))
    val model = Fixture().viewModel(saved)
    val store = ViewModelStore().apply { put("snapshot", model) }
    try {
      withContext(Dispatchers.Main) { model.refreshSnapshotTimestamp(1L) }
      awaitComparison(model)
      assertEquals(emptyList<Any>(), checkNotNull(model.uiState.value.rows).items)
      withContext(Dispatchers.Main) {
        model.updateSnapshotSearchKeyword("another-miss")
        model.updateSnapshotSearchKeyword("")
      }
      val restored = withTimeout(5_000) {
        model.uiState.first { it.rows?.renderState?.highlightText == "" }
      }
      assertEquals(1L, restored.timestamp)
      assertEquals(1L, checkNotNull(restored.rows).items.single().versionCodeDiff.old)
      assertEquals("", saved.get<String>("query"))
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun deletingDisplayedBaselineDoesNotLoseReplacementAlreadyBeingCompared() = runBlocking {
    val fixture = Fixture()
    val model = fixture.viewModel()
    val album = fixture.album()
    val store = ViewModelStore().apply {
      put("snapshot", model)
      put("album", album)
    }
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    try {
      withTimeout(5_000) { model.uiState.first { it.timestamp == 1L && !it.comparing } }
      fixture.beforeCacheWrite = {
        started.complete(Unit)
        check(release.await(5, TimeUnit.SECONDS))
      }
      withContext(Dispatchers.Main) { model.refreshSnapshotTimestamp(2L) }
      withTimeout(5_000) { started.await() }
      val deletion = async { album.deleteAndWait(1L) }
      withTimeout(5_000) { album.uiState.first { it.updating } }
      release.countDown()
      deletion.await()
      withTimeout(5_000) { model.uiState.first { it.timestamp == 2L && !it.comparing } }
      assertEquals(2L, checkNotNull(model.uiState.value.rows).items.single().versionCodeDiff.old)
    } finally {
      release.countDown()
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun deletingBaselineSelectsRemainingSnapshotThenClearsTheLastOne() = runBlocking {
    val fixture = Fixture()
    val model = fixture.viewModel()
    val album = fixture.album()
    val store = ViewModelStore().apply {
      put("snapshot", model)
      put("album", album)
    }
    try {
      withTimeout(5_000) { model.uiState.first { it.timestamp == 1L && !it.comparing } }
      album.deleteAndWait(1L)
      withTimeout(5_000) { model.uiState.first { it.timestamp == 2L && !it.comparing } }
      album.deleteAndWait(2L)
      withTimeout(5_000) { model.uiState.first { it.timestamp == 0L && !it.comparing } }
      assertEquals(true, album.uiState.value.closeRequested)
      assertEquals(emptyList<Any>(), checkNotNull(model.uiState.value.rows).items)
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun retainedSystemChangesUseTheCurrentLanguageForTextAndAccessibility() = runBlocking {
    val fixture = Fixture()
    fixture.systemProps = """{"ro.build.version.security_patch":"old"}"""
    val model = fixture.viewModel()
    val store = ViewModelStore().apply { put("snapshot", model) }
    try {
      withContext(Dispatchers.Main) { model.refreshSnapshotTimestamp(1L) }
      val state = withTimeout(5_000) { model.uiState.first { it.systemProps.isNotEmpty() } }
      val context = InstrumentationRegistry.getInstrumentation().targetContext
      val labels = listOf(Locale.US, Locale.SIMPLIFIED_CHINESE).map { locale ->
        val resources = context.createConfigurationContext(Configuration().apply { setLocale(locale) }).resources
        val prop = state.displaySystemProps(resources).single()
        val expected = resources.getString(R.string.snapshot_build_security_patch)
        assertEquals(expected, prop.label)
        assertEquals("$expected, old → new", prop.description)
        prop.label
      }
      assertEquals(2, labels.distinct().size)
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun failedComparisonAfterReplacementClearsStaleRowsAndKeepsRetryTarget() = runBlocking {
    val fixture = Fixture()
    val model = fixture.viewModel()
    val store = ViewModelStore().apply { put("snapshot", model) }
    try {
      val original = awaitComparison(model)
      assertEquals(1, checkNotNull(original.rows).items.size)
      fixture.failScan = true
      SnapshotWrites.mutate { }
      val failed = withTimeout(5_000) {
        model.uiState.first { it.comparisonId > original.comparisonId && !it.comparing }
      }
      assertEquals(0L, failed.timestamp)
      assertEquals(null, failed.dropTarget)
      assertEquals(null, failed.count)
      assertEquals(emptyList<Any>(), checkNotNull(failed.rows).items)
      assertEquals(1L, model.selectedSnapshotTimestamp)

      fixture.failScan = false
      withContext(Dispatchers.Main) { model.refreshSelectedSnapshot() }
      val recovered = awaitComparison(model)
      assertEquals(SnapshotWrites.target(1L), recovered.dropTarget)
      assertEquals(1, checkNotNull(recovered.rows).items.size)
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun failedBaselineSwitchKeepsDisplayedBaselineAndRowsTogether() = runBlocking {
    val fixture = Fixture()
    val viewModel = fixture.viewModel()
    val store = ViewModelStore().apply { put("snapshot", viewModel) }
    try {
      withContext(Dispatchers.Main) { viewModel.refreshSnapshotTimestamp(1L) }
      awaitComparison(viewModel)
      assertEquals(1L, checkNotNull(viewModel.uiState.value.rows).items.single().versionCodeDiff.old)

      fixture.failScan = true
      withContext(Dispatchers.Main) { viewModel.refreshSnapshotTimestamp(2L, shouldClearDiff = true) }
      awaitComparison(viewModel)
      assertEquals(1L, viewModel.currentTimeStamp)
      assertEquals(1L, viewModel.uiState.value.timestamp)
      assertEquals(1L, viewModel.selectedSnapshotTimestamp)
      assertEquals(1L, checkNotNull(viewModel.uiState.value.rows).items.single().versionCodeDiff.old)

      fixture.failScan = false
      withContext(Dispatchers.Main) { viewModel.refreshSnapshotTimestamp(2L) }
      awaitComparison(viewModel)
      assertEquals(2L, viewModel.currentTimeStamp)
      assertEquals(2L, viewModel.uiState.value.timestamp)
      assertEquals(2L, viewModel.selectedSnapshotTimestamp)
      assertEquals(2L, checkNotNull(viewModel.uiState.value.rows).items.single().versionCodeDiff.old)
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun failedSwitchAfterAnotherViewModelDeletesBaselineKeepsTheNewRetryTarget() = runBlocking {
    val fixture = Fixture()
    val viewModel = fixture.viewModel()
    val albumViewModel = fixture.album()
    val store = ViewModelStore().apply {
      put("snapshot", viewModel)
      put("album", albumViewModel)
    }
    try {
      withContext(Dispatchers.Main) { viewModel.refreshSnapshotTimestamp(1L) }
      awaitComparison(viewModel)
      fixture.failScan = true
      albumViewModel.deleteAndWait(1L)
      withTimeout(5_000) { viewModel.uiState.first { it.timestamp == 0L && !it.comparing && it.rows != null } }
      assertEquals(0L, viewModel.currentTimeStamp)
      assertEquals(2L, viewModel.selectedSnapshotTimestamp)
      assertEquals(emptyList<Any>(), checkNotNull(viewModel.uiState.value.rows).items)

      fixture.failScan = false
      withContext(Dispatchers.Main) { viewModel.refreshSelectedSnapshot() }
      awaitComparison(viewModel)
      assertEquals(2L, viewModel.currentTimeStamp)
      assertEquals(2L, checkNotNull(viewModel.uiState.value.rows).items.single().versionCodeDiff.old)
    } finally {
      withContext(Dispatchers.Main) { store.clear() }
    }
  }

  @Test
  fun contributionDetailUsesTheHistoricalPairOrInstalledTarget() = runBlocking {
    val album = Fixture().album()
    val app = SnapshotUpdatedAppItem("com.example.baseline", "Baseline", 1L, 2L)
    val historical = requireNotNull(album.diffFor(app))
    assertEquals(1L, historical.versionCodeDiff.old)
    assertEquals(2L, historical.versionCodeDiff.new)
    val installed = requireNotNull(album.diffFor(app.copy(currentSnapshotTimestamp = null)))
    assertEquals(3L, installed.versionCodeDiff.new)
    assertNull(album.diffFor(app.copy(previousSnapshotTimestamp = null, currentSnapshotTimestamp = null)))
  }

  @Test
  fun restartAfterNightModeChangeRebuildsTheRow() = runBlocking {
    val fixture = Fixture()
    fixture.resourceConfig.uiMode = Configuration.UI_MODE_NIGHT_NO
    fixture.compare(1L) {}
    fixture.newReader()(1L) {}
    assertEquals(1, fixture.apkScans)
    fixture.resourceConfig.uiMode = Configuration.UI_MODE_NIGHT_YES
    fixture.liveLabel = "Night label"
    assertEquals("Night label", fixture.newReader()(1L) {}?.single()?.labelDiff?.new)
    assertEquals(2, fixture.apkScans)
  }

  @Test
  fun configurationChangeDuringAnalysisRetriesBeforePublication() = runBlocking {
    val fixture = Fixture()
    fixture.resourceConfig.uiMode = Configuration.UI_MODE_NIGHT_NO
    fixture.beforeApkScan = {
      fixture.beforeApkScan = null
      fixture.resourceConfig.uiMode = Configuration.UI_MODE_NIGHT_YES
      fixture.liveLabel = "Night label"
    }
    assertEquals("Night label", fixture.compare(1L) {}?.single()?.labelDiff?.new)
    assertEquals(2, fixture.apkScans)
    fixture.newReader()(1L) {}
    assertEquals(2, fixture.apkScans)
  }

  @Test
  fun restartAfterOverlayPathChangeRebuildsTheRow() = runBlocking {
    val fixture = Fixture()
    val app = ApplicationInfo(fixture.packageInfo.applicationInfo)
    fixture.packageInfo.applicationInfo = app
    val overlays = ApplicationInfo::class.java.getField(if (OsUtils.atLeastS()) "overlayPaths" else "resourceDirs")
    overlays.set(app, emptyArray<String>())
    app.sharedLibraryFiles = arrayOf("libvendor.so")
    fixture.compare(1L) {}
    fixture.newReader()(1L) {}
    assertEquals(1, fixture.apkScans)
    overlays.set(app, arrayOf(InstrumentationRegistry.getInstrumentation().context.applicationInfo.sourceDir))
    fixture.liveLabel = "Overlay label"
    assertEquals("Overlay label", fixture.newReader()(1L) {}?.single()?.labelDiff?.new)
    assertEquals(2, fixture.apkScans)
  }

  @Test
  fun restartPrunesAnOfflineUninstallEvenWithNoNewWrites() = runBlocking {
    val fixture = Fixture().apply { includeNewApp = true }
    fixture.compare(1L) {}
    assertEquals(2, fixture.cache.size)
    fixture.includeNewApp = false
    fixture.failScan = true
    assertThrows(PackageListLoadException::class.java) { runBlocking { fixture.newReader()(1L) {} } }
    assertEquals(2, fixture.cache.size)
    fixture.failScan = false
    fixture.newReader()(1L) {}
    assertEquals(listOf(fixture.packageInfo.packageName), fixture.cache.map { it.packageName })
    assertEquals(1, fixture.cacheWrites)
  }

  @Test
  fun freshReaderReusesOnlyMatchingCompleteRowsIncludingAddedApps() = runBlocking {
    val fixture = Fixture().apply { includeNewApp = true }
    val initial = fixture.compare(1L) {}
    assertEquals(2, fixture.apkScans)
    assertEquals(initial, fixture.newReader()(1L) {})
    assertEquals(2, fixture.apkScans)

    fixture.restoredVersion = 2L
    val replaced = fixture.newReader()(1L) {}
    assertEquals(2L, replaced?.single { !it.newInstalled }?.versionCodeDiff?.old)
    assertEquals(3, fixture.apkScans)

    fixture.packageInfo.firstInstallTime++
    fixture.newReader()(1L) {}
    assertEquals(4, fixture.apkScans)
    fixture.cache = fixture.cache.map { if (it.packageName == fixture.packageInfo.packageName) it.copy(diffContent = "null") else it }
    fixture.newReader()(1L) {}
    assertEquals(5, fixture.apkScans)
  }

  @Test
  fun trackedStateAndChangedSplitInvalidateOnlyAffectedPackage() = runBlocking {
    val fixture = Fixture()
    fixture.compare(1L) {}
    fixture.tracked = true
    assertEquals(true, fixture.newReader()(1L) {}?.single()?.isTrackItem)
    assertEquals(2, fixture.apkScans)

    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val application = ApplicationInfo(instrumentation.targetContext.applicationInfo)
    fixture.packageInfo.applicationInfo = application
    application.splitSourceDirs = arrayOf(instrumentation.context.applicationInfo.sourceDir)
    fixture.newReader()(1L) {}
    assertEquals(3, fixture.apkScans)
    fixture.newReader()(1L) {}
    assertEquals(3, fixture.apkScans)
    application.splitSourceDirs = emptyArray()
    fixture.newReader()(1L) {}
    assertEquals(4, fixture.apkScans)
  }

  @Test
  fun independentApkReadsCanOverlapAndPublishInListOrder() = runBlocking {
    val fixture = Fixture().apply { includeNewApp = true }
    val started = CountDownLatch(minOf(2, CompareSnapshotWithInstalledAppsUseCase.scanParallelism))
    fixture.beforeApkScan = {
      started.countDown()
      assertEquals(true, started.await(5, TimeUnit.SECONDS))
    }
    val progress = mutableListOf<Int>()
    val rows = fixture.compare(1L) { progress.add(it) }.orEmpty()
    assertEquals(listOf("com.example.new", fixture.packageInfo.packageName), rows.map { it.packageName })
    assertEquals(listOf(50, 100), progress)
    assertEquals(2, fixture.cache.size)
  }

  @Test
  fun incompleteScanIsRetriedByNextReader() = runBlocking {
    val fixture = Fixture().apply { incomplete = true }
    assertEquals(1, fixture.compare(1L) {}?.size)
    fixture.incomplete = false
    assertEquals(1, fixture.newReader()(1L) {}?.size)
    assertEquals(2, fixture.apkScans)
    fixture.newReader()(1L) {}
    assertEquals(2, fixture.apkScans)
  }

  @Test
  fun ordinaryRetryAfterFailedSwitchDoesNotReusePreviousBaselineCache() = runBlocking {
    val fixture = Fixture()
    assertEquals(1L, fixture.compare(1L) {}?.single()?.versionCodeDiff?.old)
    fixture.failScan = true
    assertThrows(PackageListLoadException::class.java) {
      runBlocking { fixture.compare(2L, shouldClearDiff = true) {} }
    }
    fixture.failScan = false
    assertEquals(2L, fixture.compare(2L) {}?.single()?.versionCodeDiff?.old)
    assertEquals(1L, fixture.compare(1L) {}?.single()?.versionCodeDiff?.old)
  }

  @Test
  fun overlappingLiveScansReturnTheirOwnRowsWithoutOverwritingTheNewBaseline() = runBlocking {
    val fixture = Fixture()
    val first = fixture.whileComparisonPaused {
      assertEquals(2L, compare(2L) {}?.single()?.versionCodeDiff?.old)
    }
    assertEquals(1L, first)
    assertEquals(2L, fixture.compare(2L) {}?.single()?.versionCodeDiff?.old)
  }

  @Test
  fun unrelatedLiveInvalidationDoesNotBlockDetailRecoveryButTargetChangesDo() = runBlocking {
    val fixture = Fixture().apply {
      includeNewApp = true
      baselineServices = ""
    }
    val partial = requireNotNull(fixture.compare(1) {}).single { !it.newInstalled }
    assertEquals(true, partial.comparisonIncomplete)
    fixture.baselineServices = "[\"example.Service\"]"
    SnapshotDiffCache.invalidateLive { fixture.includeNewApp = false }
    val recovered = fixture.compare.forDetail(partial)
    assertEquals(false, recovered.comparisonIncomplete)
    assertEquals(1, recovered.removed)
    SnapshotDiffCache.invalidateLive { fixture.liveArchived = true }
    assertSame(partial, fixture.compare.forDetail(partial))
    SnapshotDiffCache.mutateInputs { fixture.liveArchived = false }
    assertSame(partial, fixture.compare.forDetail(partial))
    assertEquals(3, fixture.detailReads)
  }

  @Test
  fun replacementDuringInventoryDiscardsOldKeysBeforeLoadingDetails() = runBlocking {
    val fixture = Fixture()
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    fixture.beforeInventory = {
      fixture.beforeInventory = null
      started.complete(Unit)
      check(release.await(10, TimeUnit.SECONDS))
    }
    val comparison = async(Dispatchers.IO) { fixture.compare(1L) {} }
    try {
      withTimeout(5_000) {
        started.await()
        SnapshotDiffCache.mutateInputs { fixture.restoredVersion = 2L }
      }
    } finally {
      release.countDown()
    }
    assertEquals(2L, comparison.await()?.single()?.versionCodeDiff?.old)
    assertEquals(2, fixture.fullScans)
    assertEquals(1, fixture.detailReads)
    assertEquals(1, fixture.cacheWrites)
  }

  @Test
  fun restoreDuringLiveScanRetriesSameTimestampWithoutWritingOldRows() = runBlocking {
    val fixture = Fixture()
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val baseline = SnapshotCaptureBaseline(File(context.cacheDir, "live-comparison-test.baseline"))
    val result = fixture.whileComparisonPaused {
      baseline.restore { restoredVersion = 2L }
    }
    assertEquals(2L, result)
    assertEquals(2, fixture.fullScans)
    assertEquals(1, fixture.cacheWrites)
  }

  @Test
  fun packageInvalidationDuringLiveScanDiscardsThePendingWrite() = runBlocking {
    val fixture = Fixture()
    fixture.whileComparisonPaused {
      SnapshotDiffCache.invalidateLive { removed = true }
    }
    assertEquals(2, fixture.fullScans)
    assertEquals(0, fixture.cacheWrites)
  }

  @Test
  fun cancellationAfterAnalysisSkipsThePendingWrite() = runBlocking {
    val fixture = Fixture()
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val comparison = async(Dispatchers.IO) {
      fixture.compare(1L) {
        started.complete(Unit)
        check(release.await(10, TimeUnit.SECONDS))
      }
    }
    try {
      withTimeout(5_000) { started.await() }
      comparison.cancel()
    } finally {
      release.countDown()
      comparison.cancelAndJoin()
    }
    assertEquals(0, fixture.cacheWrites)
  }

  // Hold the last progress callback after the diff is computed, before cache publication.
  private suspend fun Fixture.whileComparisonPaused(action: suspend Fixture.() -> Unit): Long? = coroutineScope {
    val started = CompletableDeferred<Unit>()
    val release = CountDownLatch(1)
    val comparison = async(Dispatchers.IO) {
      compare(1L) {
        started.complete(Unit)
        check(release.await(10, TimeUnit.SECONDS))
      }
    }
    try {
      withTimeout(5_000) {
        started.await()
        action()
      }
    } finally {
      release.countDown()
    }
    comparison.await()?.single()?.versionCodeDiff?.old
  }

  @Test
  fun canceledBaselineWriteCannotOverwriteTheFollowingComparisonCache() = runBlocking {
    val fixture = Fixture()
    fixture.compare(1L) {}
    val writing = CompletableDeferred<Unit>()
    val releaseWrite = CountDownLatch(1)
    fixture.beforeCacheWrite = {
      fixture.beforeCacheWrite = null
      writing.complete(Unit)
      check(releaseWrite.await(5, TimeUnit.SECONDS))
    }
    val canceled = async(Dispatchers.IO) { fixture.compare(2L, shouldClearDiff = true) {} }
    try {
      withTimeout(5_000) { writing.await() }
      canceled.cancel()
      val retry = async(Dispatchers.IO) { fixture.compare(1L) {} }
      assertNull(withTimeoutOrNull(100) { retry.await() })
      releaseWrite.countDown()
      canceled.cancelAndJoin()
      assertEquals(1L, retry.await()?.single()?.versionCodeDiff?.old)
      assertEquals(1L, fixture.compare(1L) {}?.single()?.versionCodeDiff?.old)
    } finally {
      releaseWrite.countDown()
      canceled.cancelAndJoin()
    }
  }

  private suspend fun TimeNodeViewModel.deleteAndWait(timestamp: Long) {
    withContext(Dispatchers.Main) { delete(SnapshotWrites.target(timestamp)) }
    val result = withTimeout(5_000) { uiState.first { !it.updating } }
    check(!result.updateFailed)
  }

  private suspend fun awaitComparison(viewModel: SnapshotListViewModel) = withTimeout(5_000) {
    viewModel.uiState.first { !it.comparing && it.rows != null }
  }

  private class Fixture {
    @Volatile var fullScans = 0
    var beforeInventory: (() -> Unit)? = null
    var detailReads = 0
    var baselineServices = "[]"
    var liveArchived = false

    var restoredVersion: Long? = null
    var cacheWrites = 0
    val resourceConfig = Configuration(InstrumentationRegistry.getInstrumentation().targetContext.resources.configuration)

    @Volatile var failScan = false

    val capture = kotlinx.coroutines.flow.MutableStateFlow<CaptureState>(CaptureState.Idle)

    @Volatile var removed = false

    @Volatile var beforeCacheWrite: (() -> Unit)? = null
    var systemProps: String? = null
    private val timeStamps = MutableStateFlow(listOf(1L, 2L))
    private val selection = SnapshotSelection(object : SnapshotSelectionRepository {
      override var currentTimestamp = 1L
    })
    private val previous = SnapshotItem(
      id = null, packageName = "com.example.baseline", timeStamp = 1L, label = "Baseline",
      versionName = "1", versionCode = 1L, isArchived = false, installedTime = 1L,
      lastUpdatedTime = 1L, isSystem = false, abi = 0, targetApi = 35,
      nativeLibs = "[]", services = "[]", activities = "[]", receivers = "[]", providers = "[]",
      permissions = "[]", metadata = "[]", packageSize = 1L, compileSdk = 35, minSdk = 24
    )
    private val current = previous.copy(versionCode = 3L, lastUpdatedTime = 3L, statsVersion = SnapshotItem.CURRENT_STATS_VERSION, dexStatsAvailable = true, resourceStatsAvailable = true)
    val packageInfo = PackageInfo().apply {
      applicationInfo = InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo
      packageName = current.packageName
      @Suppress("DEPRECATION")
      versionCode = current.versionCode.toInt()
      lastUpdateTime = current.lastUpdatedTime
    }
    var cache = emptyList<SnapshotDiffStoringItem>()
    private val repository = fake<SnapshotRepository> { method, args ->
      when (method) {
        "observeTarget" -> timeStamps.map { nodes ->
          val requested = args[0] as Long
          val target = requested.takeIf { it in nodes } ?: nodes.maxOrNull()
          target?.let { SnapshotTimestampCount(it, 1) }
        }

        "getSnapshot" -> previous.copy(timeStamp = args[0] as Long, versionCode = args[0] as Long)

        "getSnapshotPair" -> {
          val before = (args[0] as Long?)?.let { previous.copy(timeStamp = it, versionCode = it) }
          val after = args[1] as Long
          before to previous.copy(timeStamp = after, versionCode = after)
        }

        "getComparisonCandidates" -> {
          val old = args[0] as Long
          val new = args[1] as Long
          if (old in timeStamps.value && new in timeStamps.value) {
            SnapshotComparisonLists(
              listOf(previous.copy(timeStamp = old, versionCode = restoredVersion ?: old)),
              listOf(previous.copy(timeStamp = new, versionCode = restoredVersion ?: new))
            )
          } else {
            null
          }
        }

        "getComparisonKeys" -> if (args[0] as Long in timeStamps.value) {
          mapOf(previous.packageName to previous.copy(versionCode = restoredVersion ?: (args[0] as Long)).comparisonKey())
        } else {
          null
        }

        "getComparisonDetails" -> {
          detailReads++
          listOf(previous.copy(timeStamp = args[0] as Long, versionCode = restoredVersion ?: (args[0] as Long), services = baselineServices))
        }

        "getTimeStamp" -> TimeStampItem(args[0] as Long, null, systemProps)

        "getTimeStamps" -> timeStamps.value.map { TimeStampItem(it, null, null) }

        "hasTimestamp" -> (args[0] as Long) in timeStamps.value

        "recoverSelection" -> Unit

        "deleteSnapshotsAndTimeStamp" -> {
          timeStamps.value = timeStamps.value.filterNot { it == args[0] }
          Unit
        }

        "getTrackItem" -> if (tracked && args[0] == packageInfo.packageName) TrackItem(packageInfo.packageName) else null

        "getTrackItems" -> if (tracked) listOf(TrackItem(packageInfo.packageName)) else emptyList()

        "getSnapshotCountsByTimestamp" -> timeStamps.value.associateWith { 1 }

        "deleteSnapshotDiff" -> {
          cache = cache.filterNot { it.packageName == args[0] }
          Unit
        }

        "getSnapshotDiffs" -> cache.filter { it.packageName in (args[0] as List<*>) }

        "deleteAllSnapshotDiffItems" -> {
          cache = emptyList()
          Unit
        }

        "publishSnapshotDiffs" -> {
          @Suppress("UNCHECKED_CAST")
          val items = args[0] as List<SnapshotDiffStoringItem>
          if (items.isNotEmpty()) {
            beforeCacheWrite?.invoke()
            cacheWrites++
          }
          val installedNames = args[1] as Set<*>
          cache = (cache.filter { it.packageName in installedNames } + items).associateBy { it.packageName }.values.toList()
          Unit
        }

        else -> error("Unexpected snapshot operation: $method")
      }
    }
    private val installed = fake<InstalledAppRepository> { method, args ->
      when (method) {
        "getFreshApplication" -> packageInfo.takeIf { !removed && it.packageName == args[0] }

        "getApplicationMap" -> {
          beforeInventory?.invoke()
          if (args[0] == true) fullScans++
          if (failScan) throw PackageListLoadException(IllegalStateException("scan failed"))
          buildMap {
            if (!removed) put(packageInfo.packageName, packageInfo)
            if (includeNewApp) {
              val added = PackageInfo().apply {
                packageName = "com.example.new"
                applicationInfo = packageInfo.applicationInfo
              }
              put(added.packageName, added)
            }
          }
        }

        "getApplicationCount" -> if (removed) 0 else 1

        "getApexPackageNames" -> emptySet<String>()

        else -> error("Unexpected installed-app operation: $method")
      }
    }
    private val settings = fake<SnapshotSettingsRepository> { method, _ ->
      when (method) {
        "getOptions" -> 0
        "getListDisplayOptions" -> SnapshotListDisplayOptions()
        else -> error("Unexpected settings operation: $method")
      }
    }
    private val compareItems = CompareSnapshotItemsUseCase()
    var beforeApkScan: (() -> Unit)? = null
    private val scanCount = AtomicInteger()
    val apkScans get() = scanCount.get()
    var includeNewApp = false
    var incomplete = false
    var liveLabel = "Baseline"
    var tracked = false
    private val factory = object : SnapshotItemFactory {
      override fun create(packageManager: PackageManager, packageInfo: PackageInfo): SnapshotRead {
        beforeApkScan?.invoke()
        scanCount.incrementAndGet()
        return SnapshotRead(current.copy(packageName = packageInfo.packageName, label = liveLabel, dexStatsAvailable = !incomplete, isArchived = liveArchived))
      }
    }
    val compare = newReader()

    fun newReader() = CompareSnapshotDiffsUseCase(
      repository,
      CompareTrackedSnapshotListsUseCase(repository, CompareSnapshotListsUseCase(compareItems)),
      CompareSnapshotWithInstalledAppsUseCase(
        InstrumentationRegistry.getInstrumentation().targetContext.packageManager,
        installed,
        factory,
        compareItems,
        ProtoSnapshotArchiveCodec()
      ) { snapshotResourceConfiguration(resourceConfig) }
    )

    private val compareInstalled = CompareSnapshotItemWithInstalledAppUseCase(
      InstrumentationRegistry.getInstrumentation().targetContext.packageManager,
      repository,
      installed,
      factory,
      compareItems
    )

    fun album(): TimeNodeViewModel {
      val koin = GlobalContext.get()
      return TimeNodeViewModel(
        savedState = SavedStateHandle(),
        repository = repository,
        buildList = koin.get(),
        contributions = koin.get(),
        deleteNode = DeleteSnapshotTimeStampUseCase(repository, selection),
        retention = koin.get(),
        compareContribution = CompareSnapshotContributionUseCase(repository, compareInstalled, compareItems),
        iconSources = GetSnapshotPackageIconSourcesUseCase(installed),
        formatTimestamp = koin.get()
      )
    }

    fun viewModel(saved: SavedStateHandle = SavedStateHandle()): SnapshotListViewModel {
      val koin = GlobalContext.get()
      val iconSources = GetSnapshotPackageIconSourcesUseCase(installed)
      return SnapshotListViewModel(
        saved,
        repository = repository,
        compareSnapshotDiffs = compare,
        compareSnapshotItemWithInstalledApp = compareInstalled,
        snapshotDashboardCounter = SnapshotDashboardCounter(repository, installed),
        buildSnapshotCapturePlanUseCase = koin.get(),
        buildSnapshotListUpdatePlanUseCase = BuildSnapshotListUpdatePlanUseCase(iconSources, installed, settings),
        buildSnapshotSystemPropDisplayDataUseCase = BuildSnapshotSystemPropDisplayDataUseCase(repository) { mapOf("ro.build.version.security_patch" to "new") },
        formatSnapshotTimestampUseCase = koin.get(),
        snapshotSelection = selection,
        snapshotSettingsRepository = settings,
        snapshotTrackChangeRepository = koin.get(),
        captureState = capture,
        packageChanges = kotlinx.coroutines.flow.emptyFlow()
      )
    }
  }

  companion object {
    private inline fun <reified T> fake(crossinline invoke: (String, Array<out Any?>) -> Any?): T {
      return Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
        invoke(method.name, args.orEmpty())
      } as T
    }
  }
}
