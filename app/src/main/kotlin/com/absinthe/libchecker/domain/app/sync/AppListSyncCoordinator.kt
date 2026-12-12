package com.absinthe.libchecker.domain.app.sync

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.usecase.ObserveAppListLoadingUseCase
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.model.PackageDisplayChange
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

// One writer and one package subscription per home ViewModelStore, including across recreation.
internal class AppListSyncCoordinator(
  items: Flow<List<LCItem>>,
  changes: Flow<List<PackageChangeState>>,
  private val hasItems: suspend () -> Boolean,
  private val initialize: suspend ((Int) -> Unit) -> Boolean,
  private val sync: suspend (SyncAppListChangesUseCase.Request) -> SyncAppListChangesUseCase.Result,
  observeLoading: ObserveAppListLoadingUseCase,
  private val initialization: AppListInitializationStore,
  private val scans: FeatureScanCoordinator,
  displayChanges: StateFlow<PackageDisplayChange> = MutableStateFlow(PackageDisplayChange()),
  scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
  private val io: CoroutineDispatcher = Dispatchers.IO
) : ViewModel(scope) {
  private val snapshots = AppListSnapshots(items, viewModelScope, displayChanges)
  val displayItemsFlow = snapshots.displayItems
  val latestSnapshot get() = snapshots.latest
  fun onFeedbackHandled(revision: Long) = snapshots.onFeedbackHandled(revision)
  fun currentAppItem(row: LCItem) = snapshots.currentItem(row)

  private val queue = AppListChangeRequestQueue()
  private val writer = Mutex()
  private var changeJob: Job? = null
  private var databaseRevision = initialization.databaseRevision.value
  private var initialRefreshRequested = false
  private var manualRefreshStart: TimeSource.Monotonic.ValueTimeMark? = null
  private val refreshing = MutableStateFlow(false)
  val toolbarLoading = observeLoading(refreshing)
  private val progress = MutableStateFlow<Int?>(null)
  val initProgress = progress.asStateFlow()
  val initializing get() = progress.value != null
  var appListInitialized = false
    private set

  private val effects = MutableSharedFlow<Effect>()
  val effect = effects.asSharedFlow()
  private var featuresPending = false

  val packageChanges = changes.onEach { enqueue(it, showLoadingFeedback = false) }
    .shareIn(viewModelScope, SharingStarted.Eagerly, replay = 0)

  init {
    addCloseable(scans.attach())
    viewModelScope.launch {
      initialization.databaseRevision.collect { revision ->
        if (revision != databaseRevision) initItems()
      }
    }
  }

  private fun runPendingFeatures() {
    if (!featuresPending || initializing || changeJob?.isActive == true) return
    featuresPending = false
    scans.request()
  }

  val isFirstLaunch get() = !initialization.hasInitializedList

  val needsInitialScan get() = !appListInitialized && isFirstLaunch

  fun initializeIfNeeded() {
    if (needsInitialScan) initItems()
  }

  fun onListDisplayed() {
    if (appListInitialized) initialization.markDisplayed(databaseRevision)
  }

  fun onPermissionRequired() {
    initialization.hasInitializedList = false
  }

  fun initializeHarmonyIfNeeded(start: () -> Unit) {
    if (!initialization.needsHarmonyInitialization) return
    start()
    initialization.markHarmonyInitialized()
  }

  fun reloadApps() {
    if (initializing) return
    initialization.hasInitializedList = false
    initItems()
    emit(Effect.ShowApps)
  }

  fun initItems() {
    if (initializing) return
    snapshots.beginWrite()
    appListInitialized = false
    progress.value = 0
    if (changeJob?.isActive == true) {
      queue.start(null, defer = true)
      changeJob?.cancel()
    }
    viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
      var failed = false
      try {
        // A replacement can commit during a batched initialization. Keep the display
        // gate closed and rebuild from this device before publishing or marking success.
        do {
          appListInitialized = false
          databaseRevision = initialization.databaseRevision.value
          failed = false
          appListInitialized = try {
            writer.withLock {
              withContext(io) { initialize { progress.value = it } }
            }
          } catch (e: PackageListLoadException) {
            Timber.w(e)
            failed = true
            false
          }
        } while (isActive && databaseRevision != initialization.databaseRevision.value)
      } finally {
        progress.value = null
        val deferred = queue.takeDeferred()
        if (appListInitialized) featuresPending = true
        if (isActive && deferred != null) startChange(deferred)
        snapshots.endWrite(appListInitialized)
        if (isActive) {
          if (failed) emit(Effect.PackageListLoadFailed(initializing = true))
          if (appListInitialized) emit(Effect.Initialized)
          if (deferred == null && changeJob?.isActive != true) emit(Effect.Idle)
          runPendingFeatures()
        }
      }
    }
  }

  fun requestInitialRefresh() {
    if (initialRefreshRequested) return
    initialRefreshRequested = true
    requestChange()
  }

  fun requestChange(showLoadingFeedback: Boolean = false) {
    enqueue(null, showLoadingFeedback)
  }

  private fun enqueue(changes: List<PackageChangeState>?, showLoadingFeedback: Boolean) {
    if (showLoadingFeedback) {
      manualRefreshStart = TimeSource.Monotonic.markNow()
      refreshing.value = true
    }
    queue.start(changes, defer = initializing)?.let(::startChange)
  }

  private fun startChange(request: AppListChangeRequestQueue.ChangeRequest) {
    // Hold the snapshot gate across replacement, even if cancellation finishes synchronously.
    snapshots.beginWrite()
    changeJob?.cancel()
    changeJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
      var changed = false
      val replacements = mutableSetOf<String>()
      try {
        runCatching {
          writer.withLock {
            if (!withContext(io) { hasItems() } && !appListInitialized) return@withLock
            refreshing.value = true
            for (input in queue.buildSyncRequests(request)) {
              val result = withContext(io) {
                sync(input).also {
                  if (it is SyncAppListChangesUseCase.Result.Changed) {
                    changed = true
                    replacements += it.replacements
                  }
                }
              }
              if (result == SyncAppListChangesUseCase.Result.Canceled) return@withLock
            }
            if (queue.isCurrent(request)) {
              queue.consumeSyncedRequest(request)
              featuresPending = true
            }
          }
        }.getOrElse { e ->
          if (e !is PackageListLoadException) throw e
          if (queue.isCurrent(request)) {
            Timber.w(e)
            emit(Effect.PackageListLoadFailed(initializing = false))
          }
        }
      } finally {
        snapshots.endWrite(changed, replacements)
        if (isActive && queue.isCurrent(request)) {
          manualRefreshStart?.let { delay(450L - it.elapsedNow().inWholeMilliseconds) }
          if (queue.isCurrent(request)) {
            manualRefreshStart = null
            refreshing.value = false
            changeJob = null
            emit(Effect.Idle)
            runPendingFeatures()
          }
        }
      }
    }
  }

  private fun emit(event: Effect) {
    viewModelScope.launch { effects.emit(event) }
  }

  sealed interface Effect {
    data class PackageListLoadFailed(val initializing: Boolean) : Effect
    data object ShowApps : Effect
    data object Initialized : Effect
    data object Idle : Effect
  }
}
