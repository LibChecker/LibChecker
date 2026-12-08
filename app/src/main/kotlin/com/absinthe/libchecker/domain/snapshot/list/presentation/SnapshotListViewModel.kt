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
import com.absinthe.libchecker.domain.snapshot.track.repository.SnapshotTrackChangeRepository
import com.absinthe.libchecker.services.CaptureState
import com.absinthe.libraries.utils.manager.TimeRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
  private val captureState: StateFlow<CaptureState>,
  packageChanges: Flow<PackageChangeState>
) : ViewModel() {
  private val state = MutableStateFlow(SnapshotUiState())
  internal val uiState = state.asStateFlow()
  val searchQuery = savedState.getStateFlow("query", "")
  private val failures = Channel<Unit>(Channel.CONFLATED)
  val effect = failures.receiveAsFlow()
  private val progress = MutableStateFlow(0)
  val comparingProgress = progress.asStateFlow()
  private var items = emptyList<SnapshotDiffItem>()
  private var displayedItems = items
  private var rowsJob: Job? = null
  private var dashboardJob: Job? = null
  private var dashboardDirty = false
  private var observedTarget: SnapshotTimestampCount? = null
  private val sync = SnapshotListSyncCoordinator(viewModelScope, ::compare, ::updatePackage)
  val selectedSnapshotTimestamp get() = snapshotSelection.getCurrentTimestamp()
  var currentTimeStamp = 0L
    private set

  init {
    val initial = captureState.value
    viewModelScope.launch {
      captureState.collect { capture ->
        if (capture is CaptureState.Active) {
          sync.pauseForCapture()
        } else if (capture is CaptureState.Finished && capture != initial) {
          if (capture.timestamp == null) reportLoadFailure()
          beginComparison()
          sync.resumeAfterCapture(Target(selectedSnapshotTimestamp, true))
        }
      }
    }
    viewModelScope.launch {
      snapshotSelection.observeTarget(repository).collect { target ->
        if (target.timestamp == selectedSnapshotTimestamp) {
          observedTarget = target
          refreshSelectedSnapshot(true)
        }
      }
    }
    viewModelScope.launch { packageChanges.collect(::handlePackageChanged) }
  }

  fun onVisible() {
    if (snapshotTrackChangeRepository.consumeChanged()) refreshSelectedSnapshot()
  }

  fun handlePackageChanged(change: PackageChangeState) = sync.changed(change.packageName)

  fun refreshSnapshotTimestamp(timestamp: Long, shouldClearDiff: Boolean = false) {
    if (timestamp == selectedSnapshotTimestamp) {
      refreshSelectedSnapshot(shouldClearDiff)
    } else {
      beginComparison()
      snapshotSelection.setCurrentTimestamp(timestamp)
      // A rapid A → B → A switch can be conflated before Room observes B.
      if (observedTarget?.timestamp == timestamp) sync.refresh(Target(timestamp, shouldClearDiff))
    }
  }

  fun refreshSelectedSnapshot(shouldClearDiff: Boolean = false) {
    beginComparison()
    sync.refresh(Target(selectedSnapshotTimestamp, shouldClearDiff))
  }

  private fun beginComparison() {
    dashboardJob?.cancel()
    rowsJob?.cancel()
    progress.value = 0
    state.value = state.value.copy(comparing = true)
  }

  private suspend fun compare(target: Target) {
    val timestamp = target.timestamp
    if (timestamp != selectedSnapshotTimestamp) return
    try {
      val timer = TimeRecorder().apply { start() }
      val result = withContext(Dispatchers.IO) {
        compareSnapshotDiffs(timestamp, shouldClearDiff = target.clearCache) { progress.value = it }
      }
      if (selectedSnapshotTimestamp != timestamp) return
      timer.end()
      Timber.d("compareDiff: $timer")
      items = result.orEmpty()
      currentTimeStamp = timestamp
    } catch (e: Exception) {
      currentCoroutineContext().ensureActive()
      Timber.w(e)
      val previous = state.value.timestamp
      val exists = withContext(Dispatchers.IO) {
        previous != 0L && repository.getTimeStamps().any { it.timestamp == previous }
      }
      if (selectedSnapshotTimestamp != timestamp) return
      if (exists) {
        currentTimeStamp = previous
        items = displayedItems
        snapshotSelection.replaceIfSelected(timestamp, previous)
      } else {
        currentTimeStamp = 0L
        items = emptyList()
      }
      reportLoadFailure()
    }
    dashboardDirty = true
    buildRows()
  }

  private suspend fun updatePackage(name: String) {
    val timestamp = currentTimeStamp
    if (timestamp == 0L || timestamp != selectedSnapshotTimestamp) return
    try {
      val item = withContext(Dispatchers.IO) {
        SnapshotDiffCache.exclusive { repository.deleteSnapshotDiff(name) }
        compareSnapshotItemWithInstalledApp(timestamp, name)
      }
      if (timestamp != selectedSnapshotTimestamp) return
      val remaining = items.filterNot { it.packageName == name }
      items = if (item == null) remaining else remaining + item
      dashboardDirty = true
      buildRows()
    } catch (e: Exception) {
      currentCoroutineContext().ensureActive()
      Timber.w(e)
      reportLoadFailure()
    }
  }

  fun updateSnapshotSearchKeyword(keyword: String) {
    if (searchQuery.value == keyword) return
    savedState["query"] = keyword
    refreshRows()
  }

  fun refreshRows() {
    if (!sync.comparing || !state.value.comparing) buildRows()
  }

  private fun buildRows() {
    rowsJob?.cancel()
    rowsJob = viewModelScope.launch {
      val timestamp = currentTimeStamp
      val rows = try {
        buildSnapshotListUpdatePlanUseCase(items, searchQuery.value)
      } catch (e: Exception) {
        ensureActive()
        Timber.w(e)
        reportLoadFailure()
        state.value.rows?.takeIf { state.value.timestamp == timestamp }
          ?: SnapshotListContent(emptyList(), SnapshotListRenderState(highlightText = searchQuery.value), false)
      }
      ensureActive()
      val previous = state.value.takeIf { it.timestamp == timestamp } ?: SnapshotUiState(timestamp)
      displayedItems = items
      state.value = previous.copy(rows = rows, comparing = false)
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
      try {
        val props = withContext(Dispatchers.IO) { buildSnapshotSystemPropDisplayDataUseCase(timestamp) }
        val knownCount = observedTarget?.takeIf { it.timestamp == timestamp }?.count
        val count = withContext(Dispatchers.IO) { snapshotDashboardCounter(timestamp, knownCount) }
        state.value = state.value.copy(systemProps = props, count = count)
      } catch (e: Exception) {
        ensureActive()
        Timber.w(e)
        reportLoadFailure()
      }
    }
  }

  fun isComparingActive() = state.value.comparing || state.value.rows == null
  fun shouldAutoCompareSnapshot() = captureState.value !is CaptureState.Active
  fun getFormatDateString(timestamp: Long) = formatSnapshotTimestampUseCase(timestamp)
  fun buildSnapshotCapturePlan() = buildSnapshotCapturePlanUseCase(selectedSnapshotTimestamp)
  fun getSnapshotOptions() = snapshotSettingsRepository.options
  fun getSnapshotOptionsDiff(previousOptions: Int) = previousOptions.xor(getSnapshotOptions())

  fun setSnapshotOption(option: Int, enabled: Boolean): Int {
    val options = getSnapshotOptions().withOption(option, enabled)
    snapshotSettingsRepository.options = options
    return options
  }

  private fun reportLoadFailure() {
    failures.trySend(Unit)
  }
}
