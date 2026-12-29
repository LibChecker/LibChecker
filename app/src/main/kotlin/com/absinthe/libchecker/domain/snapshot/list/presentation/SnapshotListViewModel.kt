package com.absinthe.libchecker.domain.snapshot.list.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.constant.options.withOption
import com.absinthe.libchecker.database.entity.SnapshotTimestampCount
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotDiffsUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemWithInstalledAppUseCase
import com.absinthe.libchecker.domain.snapshot.display.FormatSnapshotTimestampUseCase
import com.absinthe.libchecker.domain.snapshot.display.SnapshotDashboardCounter
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotListContent
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotListRenderState
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotCapturePlanUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotListUpdatePlanUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotSystemPropDisplayDataUseCase
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotListSyncCoordinator
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotListSyncCoordinator.Target
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import com.absinthe.libchecker.domain.snapshot.track.repository.SnapshotTrackChangeRepository
import com.absinthe.libchecker.services.CaptureState
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

internal class SnapshotListViewModel(
  private val savedState: SavedStateHandle,
  private val repository: SnapshotRepository,
  private val compareSnapshotDiffs: CompareSnapshotDiffsUseCase,
  private val compareSnapshotItemWithInstalledApp: CompareSnapshotItemWithInstalledAppUseCase,
  private val snapshotDashboardCounter: SnapshotDashboardCounter,
  private val buildSnapshotCapturePlanUseCase: BuildSnapshotCapturePlanUseCase,
  private val buildSnapshotListUpdatePlanUseCase: BuildSnapshotListUpdatePlanUseCase,
  private val buildSnapshotSystemPropDisplayDataUseCase: BuildSnapshotSystemPropDisplayDataUseCase,
  private val formatSnapshotTimestampUseCase: FormatSnapshotTimestampUseCase,
  private val snapshotSelection: SnapshotSelection,
  private val snapshotSettingsRepository: SnapshotSettingsRepository,
  private val snapshotTrackChangeRepository: SnapshotTrackChangeRepository,
  captureState: StateFlow<CaptureState>,
  packageChanges: Flow<List<PackageChangeState>>
) : ViewModel() {
  private val state = MutableStateFlow(SnapshotUiState(query = savedState["query"] ?: "", capture = captureState.value))
  internal val uiState = state.asStateFlow()
  sealed interface Failure {
    data object PackageList : Failure
    data class Capture(val result: CaptureState.Finished) : Failure
  }

  // Refreshing after a failed capture can itself fail while the tab is hidden.
  // Conflate each reason separately, and discard advice superseded by a later capture.
  private val loadFailures = Channel<Failure.PackageList>(Channel.CONFLATED)
  private val captureFailures = Channel<Failure.Capture>(Channel.CONFLATED)
  val effect = merge(captureFailures.receiveAsFlow(), loadFailures.receiveAsFlow())
    .filter { it !is Failure.Capture || it.result == captureState.value }
  private var items = emptyList<SnapshotDiffItem>()
  private var displayedItems = items
  private var comparedTarget = state.value.dropTarget
  private var rowsJob: Job? = null
  private var dashboardJob: Job? = null
  private var dashboardDirty = false
  private var observedTarget: SnapshotTimestampCount? = null
  private val sync = SnapshotListSyncCoordinator(viewModelScope, ::compare, ::updatePackages)

  // A temporary comparison must not change the persisted selection or its publication receipt.
  private var previewTimestamp: Long? = null
  private var displayedPreview = false
  val selectedSnapshotTimestamp get() = previewTimestamp ?: snapshotSelection.getCurrentTimestamp()

  private var previewJob: Job? = null

  private fun clearPreview() {
    previewJob?.cancel()
    previewJob = null
    previewTimestamp = null
  }

  internal fun preview(timestamp: Long?) {
    if (timestamp == null && previewTimestamp == null) return
    clearPreview()
    if (timestamp == null) {
      refreshSelectedSnapshot()
      return
    }
    previewTimestamp = timestamp
    beginComparison()
    // Keep the persisted selection observer alive for publication recovery. The DAO can
    // return the newest remaining node when the previewed timestamp has been deleted.
    previewJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
      SnapshotWrites.revisions.collectLatest {
        repository.observeTarget(timestamp).collect { target ->
          if (target?.timestamp != timestamp) {
            preview(null)
          } else {
            observedTarget = target
            refreshSelectedSnapshot()
          }
        }
      }
    }
    previewJob?.start()
  }

  var currentTimeStamp = 0L
    private set

  init {
    val initial = captureState.value
    viewModelScope.launch {
      captureState.collect { capture ->
        if (capture is CaptureState.Finished && capture != initial) {
          if (capture.timestamp == null) captureFailures.trySend(Failure.Capture(capture))
          beginComparison(capture)
          sync.resumeAfterCapture(Target(selectedSnapshotTimestamp, true))
        } else {
          if (capture is CaptureState.Active) sync.pauseForCapture()
          state.value = state.value.copy(capture = capture)
        }
      }
    }
    viewModelScope.launch {
      SnapshotWrites.revisions.collectLatest {
        snapshotSelection.observeTarget(repository).collect { target ->
          if (previewTimestamp == null && target.timestamp == selectedSnapshotTimestamp) {
            observedTarget = target
            refreshSelectedSnapshot()
          }
        }
      }
    }
    viewModelScope.launch { packageChanges.collect(::handlePackagesChanged) }
  }

  val trackRevisions = snapshotTrackChangeRepository.revisions
  private var observedTrackRevision = trackRevisions.value

  fun onTrackRevision(revision: Long) {
    if (revision == observedTrackRevision) return
    observedTrackRevision = revision
    refreshSelectedSnapshot()
  }

  fun handlePackagesChanged(changes: List<PackageChangeState>) = sync.changed(changes.map { it.packageName })

  fun refreshSnapshotTimestamp(timestamp: Long, shouldClearDiff: Boolean = false) {
    clearPreview()
    if (timestamp == selectedSnapshotTimestamp) {
      refreshSelectedSnapshot(shouldClearDiff)
    } else {
      beginComparison()
      val comparisonId = state.value.comparisonId
      snapshotSelection.setCurrentTimestamp(timestamp)
      // A → B → A can be conflated. Only refresh if the observer didn't already start a comparison inline.
      if (observedTarget?.timestamp == timestamp && state.value.comparisonId == comparisonId) {
        sync.refresh(Target(timestamp, shouldClearDiff))
      }
    }
  }

  fun refreshSelectedSnapshot(shouldClearDiff: Boolean = false) {
    beginComparison()
    sync.refresh(Target(selectedSnapshotTimestamp, shouldClearDiff))
  }

  private fun beginComparison(capture: CaptureState = state.value.capture) {
    dashboardJob?.cancel()
    rowsJob?.cancel()
    state.value = state.value.copy(
      capture = capture,
      comparing = true,
      comparisonFailed = false,
      comparisonProgress = 0,
      comparisonId = state.value.comparisonId + 1
    )
  }

  private suspend fun compare(target: Target) {
    val timestamp = target.timestamp
    if (timestamp != selectedSnapshotTimestamp) return
    runCatching {
      val source = SnapshotWrites.target(timestamp)
      val started = TimeSource.Monotonic.markNow()
      val result = withContext(Dispatchers.IO) {
        var lastPercent = -1
        compareSnapshotDiffs(timestamp, shouldClearDiff = target.clearCache) { percent ->
          ensureActive()
          if (percent != lastPercent) {
            lastPercent = percent
            launch(Dispatchers.Main.immediate) { state.value = state.value.copy(comparisonProgress = percent) }
          }
        }
      }
      if (selectedSnapshotTimestamp != timestamp || !SnapshotWrites.isCurrent(source, timestamp)) return
      Timber.d("compareDiff: Time consumed: ${started.elapsedNow().inWholeMilliseconds}ms.")
      comparedTarget = source.takeIf { timestamp > 0 }
      items = result.orEmpty()
      currentTimeStamp = timestamp
    }.getOrElse { e ->
      if (e !is Exception) throw e
      currentCoroutineContext().ensureActive()
      Timber.w(e)
      val previous = state.value.timestamp
      val exists = withContext(Dispatchers.IO) {
        previous != 0L && repository.hasTimestamp(previous)
      }
      if (selectedSnapshotTimestamp != timestamp) return
      if (!displayedPreview && exists && SnapshotWrites.isCurrent(state.value.dropTarget, previous)) {
        currentTimeStamp = previous
        comparedTarget = state.value.dropTarget
        items = displayedItems
        if (previewTimestamp == null) snapshotSelection.replaceIfSelected(timestamp, previous)
      } else {
        comparedTarget = null
        currentTimeStamp = 0L
        items = emptyList()
      }
      state.value = state.value.copy(comparisonFailed = true)
      reportLoadFailure()
    }
    dashboardDirty = true
    buildRows()
  }

  private suspend fun updatePackages(names: Set<String>) {
    val timestamp = currentTimeStamp
    fun canMerge() = timestamp != 0L && timestamp == selectedSnapshotTimestamp && SnapshotWrites.isCurrent(comparedTarget, timestamp)
    if (!canMerge()) return
    runCatching {
      val updates = withContext(Dispatchers.IO) {
        SnapshotDiffCache.invalidateLive { names.forEach { repository.deleteSnapshotDiff(it) } }
        compareSnapshotItemWithInstalledApp.compareChanges(timestamp, names)
      }
      if (!canMerge()) return
      if (updates.size != names.size) reportLoadFailure()
      items = items.filterNot { it.packageName in updates } + updates.values.filterNotNull()
      dashboardDirty = true
      buildRows()
    }.getOrElse { e ->
      if (e !is Exception) throw e
      currentCoroutineContext().ensureActive()
      Timber.w(e)
      reportLoadFailure()
    }
  }

  fun updateSnapshotSearchKeyword(keyword: String) {
    if (state.value.query == keyword) return
    savedState["query"] = keyword
    state.value = state.value.copy(query = keyword)
    refreshRows()
  }

  private fun refreshRows() {
    if (!sync.comparing || !state.value.comparing) buildRows()
  }

  private fun buildRows() {
    rowsJob?.cancel()
    rowsJob = viewModelScope.launch {
      val timestamp = currentTimeStamp
      val sameTarget = state.value.timestamp == timestamp && state.value.dropTarget == comparedTarget
      val rows = runCatching {
        buildSnapshotListUpdatePlanUseCase(items, state.value.query)
      }.getOrElse { e ->
        if (e !is Exception) throw e
        ensureActive()
        Timber.w(e)
        state.value = state.value.copy(comparisonFailed = true)
        reportLoadFailure()
        state.value.rows?.takeIf { sameTarget }
          ?: SnapshotListContent(emptyList(), SnapshotListRenderState(highlightText = state.value.query), false)
      }
      ensureActive()
      if (timestamp != 0L && !SnapshotWrites.isCurrent(comparedTarget, timestamp)) return@launch
      val previous = state.value.takeIf { sameTarget }
        ?: state.value.copy(timestamp = timestamp, count = null, systemProps = emptyList())
      displayedItems = items
      displayedPreview = previewTimestamp != null && timestamp != snapshotSelection.getCurrentTimestamp()
      state.value = previous.copy(rows = rows, comparing = false, dropTarget = comparedTarget)
      if (dashboardDirty) {
        dashboardDirty = false
        refreshDashboard(timestamp)
      }
    }
  }

  private fun refreshDashboard(timestamp: Long) {
    dashboardJob?.cancel()
    if (timestamp == 0L) return
    dashboardJob = viewModelScope.launch {
      runCatching {
        val props = withContext(Dispatchers.IO) { buildSnapshotSystemPropDisplayDataUseCase(timestamp) }
        val knownCount = observedTarget?.takeIf { it.timestamp == timestamp }?.count
        val count = withContext(Dispatchers.IO) { snapshotDashboardCounter(timestamp, knownCount) }
        if (!SnapshotWrites.isCurrent(state.value.dropTarget, timestamp)) return@launch
        state.value = state.value.copy(systemProps = props, count = count)
      }.getOrElse { e ->
        if (e !is Exception) throw e
        ensureActive()
        Timber.w(e)
        reportLoadFailure()
      }
    }
  }

  fun getFormatDateString(timestamp: Long) = formatSnapshotTimestampUseCase(timestamp)
  fun buildSnapshotCapturePlan() = buildSnapshotCapturePlanUseCase(uiState.value.timestamp)
  fun getSnapshotOptions() = snapshotSettingsRepository.options

  fun setSnapshotOption(option: Int, enabled: Boolean): Int {
    val options = getSnapshotOptions().withOption(option, enabled)
    snapshotSettingsRepository.options = options
    refreshRows()
    return options
  }

  private fun reportLoadFailure() {
    loadFailures.trySend(Failure.PackageList)
  }
}
