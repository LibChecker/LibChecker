package com.absinthe.libchecker.domain.snapshot.list.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailDiffTextStyle
import com.absinthe.libchecker.domain.snapshot.detail.model.SnapshotDetailSection
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotCapturePlan
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotTimeNodeListData
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotPackageChangeProcessor
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotContributionData
import com.absinthe.libchecker.services.CaptureState
import com.absinthe.libchecker.services.ShootService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

const val CURRENT_SNAPSHOT = -1L

class SnapshotViewModel(
  private val savedState: SavedStateHandle,
  private val snapshotListWorkflow: SnapshotListWorkflow
) : ViewModel() {

  private val state = MutableStateFlow(SnapshotUiState())
  internal val uiState = state.asStateFlow()
  val searchQuery = savedState.getStateFlow("query", "")
  private var rowsJob: Job? = null
  private var dashboardJob: Job? = null
  private var dashboardDirty = false

  private val _effect: MutableSharedFlow<Effect> = MutableSharedFlow()
  val effect = _effect.asSharedFlow()
  private val _comparingProgress = MutableStateFlow(0)
  val comparingProgress = _comparingProgress.asStateFlow()

  private var compareDiffJob: Job? = null
  private val packageChangeProcessor = SnapshotPackageChangeProcessor(::processPackageChange)

  val selectedSnapshotTimestamp: Long
    get() = snapshotListWorkflow.selectedSnapshotTimestamp

  var currentTimeStamp: Long = 0L
    private set

  fun isComparingActive(): Boolean = state.value.comparing || state.value.rows == null

  fun shouldAutoCompareSnapshot(): Boolean = ShootService.coordinator.state.value !is CaptureState.Active

  init {
    val initial = ShootService.coordinator.state.value
    viewModelScope.launch {
      ShootService.coordinator.state.collect { capture ->
        if (capture is CaptureState.Finished && capture != initial) {
          if (capture.timestamp == null) reportLoadFailure() else refreshSnapshotTimestamp(capture.timestamp)
        }
      }
    }
  }

  suspend fun observeTargets() {
    snapshotListWorkflow.targets.collect { target ->
      if (shouldAutoCompareSnapshot() && target.timestamp == selectedSnapshotTimestamp) {
        compareDiff(target.timestamp, shouldClearDiff = true)
      }
    }
  }

  fun compareDiff(
    preTimeStamp: Long,
    currTimeStamp: Long = CURRENT_SNAPSHOT,
    shouldClearDiff: Boolean = false
  ) {
    compareDiffJob?.cancel()
    dashboardJob?.cancel()
    rowsJob?.cancel()
    state.value = state.value.copy(comparing = true)
    compareDiffJob = viewModelScope.launch {
      val diffItems = try {
        withContext(Dispatchers.IO) {
          snapshotListWorkflow.compareDiff(
            previousTimestamp = preTimeStamp,
            currentTimestamp = currTimeStamp.takeUnless { it == CURRENT_SNAPSHOT },
            shouldClearDiff = shouldClearDiff,
            onProgress = { _comparingProgress.value = it }
          )
        }
      } catch (e: PackageListLoadException) {
        ensureActive()
        Timber.w(e)
        val previousTimestamp = currentTimeStamp
        val previousSnapshotExists = withContext(Dispatchers.IO) {
          snapshotListWorkflow.getTimeStamps().any { it.timestamp == previousTimestamp }
        }
        if (previousSnapshotExists && currentTimeStamp == previousTimestamp) {
          snapshotListWorkflow.restoreSelection(preTimeStamp, previousTimestamp)
        } else {
          currentTimeStamp = 0L
          snapshotListWorkflow.clearSnapshotDiffItems()
        }
        finishComparison()
        reportLoadFailure()
        return@launch
      }
      if (selectedSnapshotTimestamp != preTimeStamp) return@launch
      snapshotListWorkflow.applyDiffItems(diffItems.orEmpty())
      currentTimeStamp = preTimeStamp
      finishComparison()
    }
  }

  fun buildSnapshotCapturePlan(): SnapshotCapturePlan {
    return snapshotListWorkflow.buildSnapshotCapturePlan()
  }

  fun getSnapshotOptions(): Int {
    return snapshotListWorkflow.getSnapshotOptions()
  }

  fun getSnapshotOptionsDiff(previousOptions: Int): Int {
    return snapshotListWorkflow.getSnapshotOptionsDiff(previousOptions)
  }

  fun setSnapshotOption(option: Int, enabled: Boolean): Int {
    return snapshotListWorkflow.setSnapshotOption(option, enabled)
  }

  fun handlePackageChanged(packageChangeState: PackageChangeState) {
    packageChangeProcessor.enqueue(viewModelScope, packageChangeState)
  }

  fun updateSnapshotSearchKeyword(keyword: String) {
    if (searchQuery.value == keyword) return
    savedState["query"] = keyword
    refreshRows()
  }

  private fun finishComparison() {
    dashboardDirty = true
    buildRows()
  }

  fun refreshRows() {
    if (compareDiffJob?.isActive != true) buildRows()
  }

  private fun buildRows() {
    rowsJob?.cancel()
    rowsJob = viewModelScope.launch {
      val timestamp = currentTimeStamp
      val rows = snapshotListWorkflow.buildRows(searchQuery.value)
      ensureActive()
      val previous = state.value.takeIf { it.timestamp == timestamp } ?: SnapshotUiState(timestamp)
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
      if (state.value.systemProps.isEmpty()) {
        val props = withContext(Dispatchers.IO) { snapshotListWorkflow.getSystemPropDisplayData(timestamp) }
        state.value = state.value.copy(systemProps = props)
      }
      try {
        val count = withContext(Dispatchers.IO) { snapshotListWorkflow.getDashboardCount(timestamp) }
        state.value = state.value.copy(count = count)
      } catch (e: PackageListLoadException) {
        Timber.w(e)
        reportLoadFailure()
      }
    }
  }

  fun getFormatDateString(timestamp: Long): String {
    return snapshotListWorkflow.getFormatDateString(timestamp)
  }

  fun consumeTrackItemsChanged(): Boolean {
    return snapshotListWorkflow.consumeTrackItemsChanged()
  }

  fun refreshSelectedSnapshot(shouldClearDiff: Boolean = false) {
    refreshSnapshotTimestamp(selectedSnapshotTimestamp, shouldClearDiff)
  }

  fun refreshSnapshotTimestamp(
    timestamp: Long,
    shouldClearDiff: Boolean = false
  ) {
    setSelectedSnapshotTimestamp(timestamp)
    compareDiff(timestamp, shouldClearDiff = shouldClearDiff)
  }

  override fun onCleared() {
    super.onCleared()
    packageChangeProcessor.cancel()
  }

  private suspend fun processPackageChange(packageChangeState: PackageChangeState) {
    withContext(Dispatchers.Main.immediate) {
      // A full comparison replaces every row. Apply queued package changes to its winning baseline.
      while (true) {
        val comparison = compareDiffJob
        comparison?.join()
        if (comparison !== compareDiffJob) continue
        val timestamp = currentTimeStamp
        if (timestamp == 0L) return@withContext
        val item = try {
          withContext(Dispatchers.IO) {
            snapshotListWorkflow.compareItemDiff(timestamp, packageChangeState.packageName)
          }
        } catch (e: PackageListLoadException) {
          if (comparison !== compareDiffJob) continue
          Timber.w(e)
          reportLoadFailure()
          return@withContext
        }
        if (comparison !== compareDiffJob || timestamp != currentTimeStamp) continue
        if (item == null) {
          snapshotListWorkflow.applyDiffItemRemove(packageChangeState.packageName)
        } else {
          snapshotListWorkflow.applyDiffItemChange(item)
        }
        dashboardDirty = true
        refreshRows()
        return@withContext
      }
    }
  }

  private fun setSelectedSnapshotTimestamp(timestamp: Long) {
    snapshotListWorkflow.setSelectedSnapshotTimestamp(timestamp)
  }

  private fun reportLoadFailure() {
    viewModelScope.launch { _effect.emit(Effect.PackageListLoadFailed) }
  }

  sealed class Effect {
    data object PackageListLoadFailed : Effect()
  }
}
