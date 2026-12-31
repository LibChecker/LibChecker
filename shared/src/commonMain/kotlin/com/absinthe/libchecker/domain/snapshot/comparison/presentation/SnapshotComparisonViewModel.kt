package com.absinthe.libchecker.domain.snapshot.comparison.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.diagnostics.SharedDiagnostics
import com.absinthe.libchecker.domain.snapshot.SnapshotComparisonSource
import com.absinthe.libchecker.domain.snapshot.comparison.model.ArchiveDocument
import com.absinthe.libchecker.domain.snapshot.comparison.model.ArchivePreparation
import com.absinthe.libchecker.domain.snapshot.comparison.model.ComparisonDashboardLabels
import com.absinthe.libchecker.domain.snapshot.comparison.model.ComparisonDashboardState
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonInputs
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonPlan
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonSide
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.model.SnapshotRecord
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

interface SnapshotComparisonReader {
  suspend fun compareRange(previous: Long, current: Long): List<SnapshotDiffItem>?
  suspend fun compareLists(previousItems: List<SnapshotRecord>, currentItems: List<SnapshotRecord>): List<SnapshotDiffItem>?
}

fun interface SnapshotTimestampFormatter {
  operator fun invoke(timestamp: Long): String
}

class SnapshotComparisonViewModel(
  private val compareSnapshotDiffs: SnapshotComparisonReader,
  private val snapshotRepository: SnapshotComparisonSource,
  private val formatSnapshotTimestampUseCase: SnapshotTimestampFormatter,
  private val comparisonWorkflow: SnapshotComparisonWorkflow
) : ViewModel() {

  private val inputs = MutableStateFlow(SnapshotComparisonInputs())
  private val result = MutableStateFlow<ComparisonResult>(ComparisonResult.Idle)
  val comparison = result.asStateFlow()
  private var comparisonJob: Job? = null
  private var receivedIntent = false

  fun acceptInitialIntent(): Boolean {
    if (receivedIntent) return false
    receivedIntent = true
    return true
  }

  fun selectSnapshot(side: SnapshotComparisonSide, timestamp: Long) {
    select(inputs.value.selectSnapshot(side, timestamp))
  }

  fun selectArchive(side: SnapshotComparisonSide, document: ArchiveDocument) {
    select(inputs.value.selectArchive(side, document))
  }

  private fun select(next: SnapshotComparisonInputs) {
    if (inputs.value == next) return
    comparisonJob?.cancel()
    result.value = ComparisonResult.Idle
    inputs.value = next
  }

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  fun dashboard(labels: ComparisonDashboardLabels): Flow<ComparisonDashboardState> = inputs.flatMapLatest { selected ->
    val initial = ComparisonDashboardStatePlanner.planState(selected, labels, formatSnapshotTimestampUseCase::invoke)
    combine(count(initial.left.dashboardCountTimestamp), count(initial.right.dashboardCountTimestamp)) { left, right ->
      ComparisonDashboardState(
        left = left?.let { initial.left.withAppsCountText(it.toString(), labels) } ?: initial.left,
        right = right?.let { initial.right.withAppsCountText(it.toString(), labels) } ?: initial.right
      )
    }.onStart { emit(initial) }
  }.distinctUntilChanged()

  private fun count(timestamp: Long?): Flow<Int?> {
    if (timestamp == null) return flowOf(null)
    return snapshotRepository.observeTarget(timestamp).map { target ->
      // The selection query can fall back to the newest snapshot after deletion.
      target?.takeIf { it.timestamp == timestamp }?.count ?: 0
    }.catch { error ->
      if (error !is Exception || error is CancellationException) throw error
      SharedDiagnostics.sink?.warn(error)
      emit(0)
    }
  }

  fun compare(iconSize: Int) {
    comparisonJob?.cancel()
    val selected = inputs.value
    if (!selected.canCompare) {
      result.value = ComparisonResult.Failed(false)
      return
    }
    result.value = ComparisonResult.Loading
    comparisonJob = viewModelScope.launch {
      // Keep materialized APK data for this comparison only. History changes
      // must not reopen a document whose temporary URI grant may have expired.
      val archives = if (selected.hasArchiveInput) {
        runCatching {
          withContext(Dispatchers.IO) { comparisonWorkflow.prepareArchives(selected, iconSize) }
        }.getOrElseRecoverable {
          ensureActive()
          SharedDiagnostics.sink?.warn(it)
          result.value = ComparisonResult.Failed(false)
          return@launch
        }
      } else {
        null
      }
      if (selected.left.isArchive && selected.right.isArchive) {
        val next = compareOnce(selected, archives)
        ensureActive()
        result.value = next
        return@launch
      }
      SnapshotDiffCache.inputRevisions.collectLatest { revision ->
        result.value = ComparisonResult.Loading
        val next = compareOnce(selected, archives)
        SnapshotDiffCache.exclusive {
          currentCoroutineContext().ensureActive()
          if (revision == SnapshotDiffCache.inputRevisions.value) result.value = next
        }
      }
    }
  }

  private suspend fun compareOnce(
    selected: SnapshotComparisonInputs,
    archives: ArchivePreparation?
  ): ComparisonResult = runCatching {
    val plan = comparisonWorkflow.buildPlan(selected, archives?.leftArchive, archives?.rightArchive)
    if (plan == null) ComparisonResult.Failed(archives?.hasNotEnoughStorageSpace == true) else evaluate(plan)
  }.getOrElseRecoverable {
    SharedDiagnostics.sink?.warn(it)
    ComparisonResult.Failed(false)
  }

  private suspend fun evaluate(plan: SnapshotComparisonPlan): ComparisonResult = withContext(Dispatchers.IO) {
    val rows = when (plan) {
      is SnapshotComparisonPlan.ArchivePair -> return@withContext ComparisonResult.PairReady(plan)
      is SnapshotComparisonPlan.TimestampRange -> compareSnapshotDiffs.compareRange(plan.previousTimestamp, plan.currentTimestamp)
      is SnapshotComparisonPlan.SnapshotLists -> compareSnapshotDiffs.compareLists(plan.lists.left, plan.lists.right)
    }
    if (rows == null) ComparisonResult.Failed(false) else ComparisonResult.Rows(rows.sortedByDescending { it.updateTime })
  }

  fun dismiss(expected: ComparisonResult) {
    if (result.compareAndSet(expected, ComparisonResult.Idle)) comparisonJob?.cancel()
  }

  fun confirm(expected: ComparisonResult.PairReady) {
    result.compareAndSet(expected, ComparisonResult.PairReady(expected.plan.copy(requiresDifferentPackageConfirmation = false)))
  }

  sealed interface ComparisonResult {
    data object Idle : ComparisonResult
    data object Loading : ComparisonResult
    class Rows(val items: List<SnapshotDiffItem>) : ComparisonResult
    class PairReady(val plan: SnapshotComparisonPlan.ArchivePair) : ComparisonResult
    class Failed(val insufficientSpace: Boolean) : ComparisonResult
  }

  fun buildSnapshotPairDiff(left: SnapshotRecord, right: SnapshotRecord): SnapshotDiffItem {
    return comparisonWorkflow.buildPairDiff(left, right)
  }
}
