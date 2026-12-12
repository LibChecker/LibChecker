package com.absinthe.libchecker.domain.app.sync

import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.usecase.ObserveAppListLoadingUseCase
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.model.PackageDisplayChange
import com.absinthe.libchecker.domain.app.repository.FeatureInitializationRepository
import com.absinthe.libchecker.domain.app.repository.FeatureInitializationState
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import com.absinthe.libchecker.domain.app.sync.SyncAppListChangesUseCase.Request
import com.absinthe.libchecker.domain.app.sync.SyncAppListChangesUseCase.Result
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppListSyncCoordinatorTest {
  private val scope = CoroutineScope(Dispatchers.Unconfined)
  private val app = LCItem("one", "One", "1", 1, 1, 1, false, 0, 0, 35, 0)
  private val rows = MutableStateFlow(listOf(app))
  private val changes = MutableSharedFlow<List<PackageChangeState>>()
  private val display = MutableStateFlow(PackageDisplayChange())
  private val markers = object : AppListInitializationStore {
    override val databaseRevision = MutableStateFlow(0L)
    override var hasInitializedList = false
    override var needsHarmonyInitialization = false
    override fun markHarmonyInitialized() {
      needsHarmonyInitialization = false
    }
  }
  private var features = 0
  private val requests = mutableListOf<Request>()
  private val displayed = mutableListOf<List<LCItem>>()
  private val featureState = MutableStateFlow(FeatureInitializationState(false, true))
  private val loading = ObserveAppListLoadingUseCase(object : FeatureInitializationRepository {
    override val state = featureState
    override val isRunning get() = featureState.value.running
  })

  private fun coordinator(
    initialize: suspend ((Int) -> Unit) -> Boolean = { true },
    sync: suspend (Request) -> Result = { Result.Changed() }
  ) = AppListSyncCoordinator(
    items = rows,
    changes = changes,
    displayChanges = display,
    hasItems = { rows.value.isNotEmpty() },
    initialize = initialize,
    sync = {
      requests.add(it)
      sync(it)
    },
    initialization = markers,
    scans = FeatureScanCoordinator({}, {}, { features++ }, Dispatchers.Unconfined, Dispatchers.Unconfined),
    observeLoading = loading,
    scope = scope,
    io = Dispatchers.Unconfined
  ).also { coordinator ->
    coordinator.displayItemsFlow.onEach { displayed.add(it.items) }.launchIn(scope)
  }

  @Test
  fun restoreRebuildsAnAlreadyDisplayedListAndRejectsOldAcknowledgements() {
    markers.hasInitializedList = true
    val finish = CompletableDeferred<Unit>()
    var scans = 0
    val coordinator = coordinator(initialize = {
      scans++
      finish.await()
      rows.value = listOf(app.copy(label = "Local"))
      true
    })
    markers.hasInitializedList = false
    markers.databaseRevision.value++
    assertTrue(coordinator.initializing)
    markers.markDisplayed(0)
    coordinator.onListDisplayed()
    assertFalse(markers.hasInitializedList)
    finish.complete(Unit)
    assertEquals(1, scans)
    assertEquals("Local", displayed.last().single().label)
    assertEquals(1, features)
    coordinator.onListDisplayed()
    assertTrue(markers.hasInitializedList)
  }

  @Test
  fun restoreDuringInitializationRepeatsBeforePublishingAndDrainsQueuedChangesOnce() = runBlocking {
    val finish = CompletableDeferred<Unit>()
    var scans = 0
    val coordinator = coordinator(initialize = {
      if (++scans == 1) {
        finish.await()
        rows.value = listOf(app.copy(label = "Stale"))
      } else {
        rows.value = listOf(app.copy(label = "Local"))
      }
      true
    })
    coordinator.initItems()
    markers.databaseRevision.value++
    markers.databaseRevision.value++
    val changed = listOf(PackageChangeState.Replaced("one"))
    changes.emit(changed)
    finish.complete(Unit)
    assertEquals(2, scans)
    assertEquals(listOf("One", "Local"), displayed.map { it.single().label })
    assertEquals(listOf(Request.ApplyPackageChanges(changed)), requests)
    assertEquals(1, features)
    assertTrue(coordinator.appListInitialized)
  }

  @Test
  fun displayOnlyUpdatesWaitForSyncWithoutCreatingReplacementFeedback() = runBlocking {
    val release = CompletableDeferred<Unit>()
    val coordinator = coordinator {
      display.value = PackageDisplayChange(1, setOf("one"))
      release.await()
      Result.NoChanges
    }
    coordinator.requestChange()
    assertEquals(1, displayed.size)
    assertEquals(0L, coordinator.latestSnapshot?.display?.revision)
    release.complete(Unit)
    val updated = checkNotNull(coordinator.latestSnapshot)
    assertEquals(2, displayed.size)
    assertEquals(1L, updated.display.revision)
    assertEquals(0L, updated.revision)
    assertTrue(updated.replacements.isEmpty())

    rows.value = listOf(app.copy(features = 32))
    coordinator.requestChange()
    assertEquals(2, displayed.size)
    assertEquals(32, coordinator.currentAppItem(app).features)

    display.value = PackageDisplayChange(2, setOf("one"))
    assertEquals(3, displayed.size)
    assertEquals(2, requests.size)
    assertEquals(0L, coordinator.latestSnapshot?.revision)
  }

  @Test
  fun twentyPackageUpdatesScheduleOneWriteAndOneReferenceRefresh() = runBlocking {
    val coordinator = coordinator()
    val notifications = mutableListOf<List<PackageChangeState>>()
    coordinator.packageChanges.onEach { notifications.add(it) }.launchIn(scope)
    val batch = List(20) { PackageChangeState.Replaced("app.$it") }
    changes.emit(batch)
    assertEquals(listOf(Request.ApplyPackageChanges(batch)), requests)
    assertEquals(listOf(batch), notifications)
  }

  @Test
  fun pendingFeaturesDoNotKeepAnIdleToolbarLoading() = runBlocking {
    rows.value = listOf(app.copy(features = -1))
    val finishSync = CompletableDeferred<Unit>()
    val coordinator = coordinator(sync = {
      finishSync.await()
      Result.NoChanges
    })
    assertFalse("Pending data is not a running scan", coordinator.toolbarLoading.first())
    coordinator.requestChange()
    assertTrue(coordinator.toolbarLoading.first())
    finishSync.complete(Unit)
    assertFalse(coordinator.toolbarLoading.first())
    featureState.value = FeatureInitializationState(true, false)
    assertTrue(coordinator.toolbarLoading.first())
    featureState.value = FeatureInitializationState(false, true)
    assertFalse("A completed scan may leave retryable records", coordinator.toolbarLoading.first())
  }

  @Test
  fun reloadRebuildsWithoutAnEffectCollectorAndCoalescesRepeatedRequests() {
    val finish = CompletableDeferred<Unit>()
    var scans = 0
    val coordinator = coordinator(initialize = {
      scans++
      finish.await()
      true
    })
    markers.hasInitializedList = true
    coordinator.reloadApps()
    coordinator.reloadApps()
    assertEquals(1, scans)
    assertTrue(coordinator.isFirstLaunch)
    finish.complete(Unit)
    assertTrue(coordinator.appListInitialized)
  }

  @Test
  fun onlyDisplayedSuccessfulInitializationSurvivesRecreation() {
    var scans = 0
    val first = coordinator(initialize = {
      scans++
      scans > 1
    })
    first.initializeIfNeeded()
    first.onListDisplayed()
    assertTrue(first.isFirstLaunch)
    first.initializeIfNeeded()
    first.initializeIfNeeded()
    assertEquals(2, scans)
    assertTrue(first.isFirstLaunch)
    first.onListDisplayed()
    val recreated = coordinator(initialize = { error("Already initialized") })
    recreated.initializeIfNeeded()
    assertFalse(recreated.isFirstLaunch)
    recreated.onPermissionRequired()
    assertTrue(recreated.isFirstLaunch)
  }

  @Test
  fun harmonyInitializationRunsOnceAcrossRecreation() {
    var starts = 0
    val first = coordinator()
    first.initializeHarmonyIfNeeded { starts++ }
    assertEquals(0, starts)
    markers.needsHarmonyInitialization = true
    first.initializeHarmonyIfNeeded { starts++ }
    coordinator().initializeHarmonyIfNeeded { starts++ }
    assertEquals(1, starts)
  }

  @After
  fun close() {
    scope.cancel()
  }

  @Test
  fun initializationDefersAndMergesChangesBeforePublishingOrStartingFeatures() = runBlocking {
    val finish = CompletableDeferred<Unit>()
    var starts = 0
    val coordinator = coordinator(
      initialize = { progress ->
        starts++
        rows.value = emptyList()
        progress(42)
        finish.await()
        rows.value = listOf(app)
        true
      },
      sync = {
        rows.value = listOf(app.copy(label = "Final"))
        Result.Changed()
      }
    )
    val notifications = mutableListOf<List<PackageChangeState>>()
    coordinator.packageChanges.onEach { notifications.add(it) }.launchIn(scope)
    coordinator.initItems()
    coordinator.initItems()
    val events = listOf(PackageChangeState.Added("one"), PackageChangeState.Replaced("one"), PackageChangeState.Removed("two"))
    changes.emit(events.take(2))
    changes.emit(events.takeLast(1))
    assertEquals(listOf(events.take(2), events.takeLast(1)), notifications)
    assertEquals(1, starts)
    assertEquals(42, coordinator.initProgress.value)
    assertEquals(0, features)
    assertTrue(requests.isEmpty())
    assertEquals(listOf(listOf(app)), displayed)
    finish.complete(Unit)
    assertEquals(listOf(Request.ApplyPackageChanges(events.takeLast(2))), requests)
    assertEquals(listOf(listOf(app), rows.value), displayed)
    assertTrue(coordinator.appListInitialized)
    assertNull(coordinator.initProgress.value)
    assertEquals(1, features)
  }

  @Test
  fun replacementWaitsForSlowCanceledWriterAndKeepsFullRefresh() = runBlocking {
    val release = CompletableDeferred<Unit>()
    val coordinator = coordinator { request ->
      if (requests.size == 1) {
        withContext(NonCancellable) {
          release.await()
          rows.value = listOf(app.copy(label = "Stale"))
        }
      } else if (request is Request.ApplyPackageChanges) {
        rows.value = listOf(app.copy(label = "Current"))
      }
      Result.Changed()
    }
    coordinator.requestChange()
    changes.emit(listOf(PackageChangeState.Added("one")))
    val replacement = PackageChangeState.Replaced("one")
    changes.emit(listOf(replacement))
    assertEquals(listOf(Request.RefreshAll), requests)
    release.complete(Unit)
    assertEquals(listOf(Request.RefreshAll, Request.ApplyPackageChanges(listOf(replacement)), Request.RefreshAll), requests)
    assertEquals(listOf("One", "Current"), displayed.map { it.single().label })
    scope.cancel()
    assertEquals(0, changes.subscriptionCount.value)
  }

  @Test
  fun recreatingTheListDoesNotRepeatTheInitialScanOrDisableManualRefresh() {
    val coordinator = coordinator()
    coordinator.requestInitialRefresh()
    coordinator.requestInitialRefresh()
    assertEquals(listOf(Request.RefreshAll), requests)
    coordinator.requestChange()
    assertEquals(2, requests.size)
  }

  @Test
  fun failedInitializationReleasesTheGateAndCanRetry() {
    var fail = true
    val coordinator = coordinator(initialize = {
      if (fail) throw PackageListLoadException(IllegalStateException())
      true
    })
    val events = mutableListOf<AppListSyncCoordinator.Effect>()
    coordinator.effect.onEach { events.add(it) }.launchIn(scope)
    coordinator.initItems()
    assertFalse(coordinator.initializing)
    assertTrue(events.contains(AppListSyncCoordinator.Effect.PackageListLoadFailed(initializing = true)))
    fail = false
    coordinator.initItems()
    assertTrue(coordinator.appListInitialized)
    assertEquals(2, displayed.size)
  }
}
