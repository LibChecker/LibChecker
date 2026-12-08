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

  val allSnapshots = snapshotListWorkflow.currentSnapshotCount
  private val state = MutableStateFlow(SnapshotUiState())
  internal val uiState = state.asStateFlow()
  val searchQuery = savedState.getStateFlow("query", "")
  private var rowsJob: Job? = null
  private var dashboardJob: Job? = null
  private var dashboardDirty = false
  val snapshotDetailContentFlow: MutableSharedFlow<List<SnapshotDetailSection>> = MutableSharedFlow()

  private val _effect: MutableSharedFlow<Effect> = MutableSharedFlow()
  val effect = _effect.asSharedFlow()
  private val _comparingProgress = MutableStateFlow(0)
  val comparingProgress = _comparingProgress.asStateFlow()

  private var compareDiffJob: Job? = null
  private var comparisonBaseline = 0L
  private val packageChangeProcessor = SnapshotPackageChangeProcessor(::processPackageChange)

  val selectedSnapshotTimestamp: Long
    get() = snapshotListWorkflow.selectedSnapshotTimestamp

  var currentTimeStamp: Long = selectedSnapshotTimestamp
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

  fun compareDiff(
    preTimeStamp: Long,
    currTimeStamp: Long = CURRENT_SNAPSHOT,
    shouldClearDiff: Boolean = false
  ) {
    compareDiffJob?.cancel()
    comparisonBaseline = preTimeStamp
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
          setSelectedSnapshotTimestamp(previousTimestamp)
        } else {
          currentTimeStamp = 0L
          snapshotListWorkflow.clearSnapshotDiffItems()
        }
        finishComparison()
        reportLoadFailure()
        return@launch
      }
      if (diffItems != null) {
        snapshotListWorkflow.applyDiffItems(diffItems)
        currentTimeStamp = preTimeStamp
        setSelectedSnapshotTimestamp(preTimeStamp)
      }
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

  fun getSnapshotAutoRemoveThreshold(): Int {
    return snapshotListWorkflow.getSnapshotAutoRemoveThreshold()
  }

  fun disableSnapshotAutoRemoveThreshold() {
    snapshotListWorkflow.disableSnapshotAutoRemoveThreshold()
  }

  suspend fun enableSnapshotAutoRemoveAndRetainLatest(threshold: Int): List<TimeStampItem> {
    return snapshotListWorkflow.enableSnapshotAutoRemoveAndRetainLatest(threshold)
  }

  suspend fun getPackageSnapshotDiff(
    packageName: String,
    previousTimestamp: Long?,
    currentTimestamp: Long?
  ): SnapshotDiffItem? {
    return snapshotListWorkflow.getPackageSnapshotDiff(packageName, previousTimestamp, currentTimestamp)
  }

  fun handlePackageChanged(packageChangeState: PackageChangeState) {
    packageChangeProcessor.enqueue(viewModelScope, packageChangeState)
  }

  fun computeDiffDetail(
    entity: SnapshotDiffItem,
    diffTextStyle: SnapshotDetailDiffTextStyle
  ) = viewModelScope.launch {
    snapshotDetailContentFlow.emit(
      buildDiffDetailContent(entity, diffTextStyle)
    )
  }

  suspend fun buildDiffDetailContent(
    entity: SnapshotDiffItem,
    diffTextStyle: SnapshotDetailDiffTextStyle
  ): List<SnapshotDetailSection> {
    return snapshotListWorkflow.buildSnapshotDetailContent(entity, diffTextStyle)
  }

  suspend fun getTimeStamps(): List<TimeStampItem> {
    return snapshotListWorkflow.getTimeStamps()
  }

  suspend fun getSnapshots(timestamp: Long, packageName: String? = null): List<SnapshotItem> {
    return snapshotListWorkflow.getSnapshots(timestamp, packageName)
  }

  suspend fun getAppListItem(packageName: String): LCItem? {
    return snapshotListWorkflow.getAppListItem(packageName)
  }

  suspend fun getSnapshotPackageIconSources(packageNames: Collection<String>) = snapshotListWorkflow.getSnapshotPackageIconSources(packageNames)

  suspend fun buildSnapshotTimeNodeListData(
    timeStamps: List<TimeStampItem>
  ): SnapshotTimeNodeListData {
    return snapshotListWorkflow.buildSnapshotTimeNodeListData(
      timeStamps = timeStamps,
      currentTimestamp = currentTimeStamp
    )
  }

  suspend fun computeSnapshotContributions(
    timeStamps: List<TimeStampItem>
  ): SnapshotContributionData {
    return snapshotListWorkflow.computeSnapshotContributions(timeStamps)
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

  suspend fun deleteSnapshotTimeStamp(timestamp: Long): List<TimeStampItem> {
    val result = snapshotListWorkflow.deleteSnapshotTimeStamp(timestamp)
    withContext(Dispatchers.Main.immediate) {
      // An older comparison can finish and reselect the deleted baseline before this callback.
      if (selectedSnapshotTimestamp == timestamp) setSelectedSnapshotTimestamp(result.selectedTimestamp)
      val replacement = selectedSnapshotTimestamp
      if (state.value.rows == null && !state.value.comparing) {
        currentTimeStamp = replacement
        return@withContext
      }
      val pending = comparisonBaseline.takeIf { compareDiffJob?.isActive == true }
      if (timestamp != currentTimeStamp && timestamp != pending) return@withContext

      // Room may already have started comparing the replacement before deletion returns.
      if (replacement != 0L) {
        if (pending != replacement) compareDiff(replacement)
      } else {
        compareDiffJob?.cancel()
        dashboardJob?.cancel()
        state.value = SnapshotUiState(comparing = true)
        currentTimeStamp = 0L
        snapshotListWorkflow.clearSnapshotDiffItems()
        finishComparison()
      }
    }
    return result.remainingTimeStamps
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
