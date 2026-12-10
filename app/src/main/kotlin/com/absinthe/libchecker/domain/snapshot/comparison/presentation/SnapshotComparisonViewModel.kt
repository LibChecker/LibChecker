package com.absinthe.libchecker.domain.snapshot.comparison.presentation

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.comparison.model.ComparisonDashboardLabels
import com.absinthe.libchecker.domain.snapshot.comparison.model.ComparisonDashboardState
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonInputs
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonPlan
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonSide
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotDiffsUseCase
import com.absinthe.libchecker.domain.snapshot.display.FormatSnapshotTimestampUseCase
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libraries.utils.manager.TimeRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
import timber.log.Timber

class SnapshotComparisonViewModel(
  private val compareSnapshotDiffs: CompareSnapshotDiffsUseCase,
  private val snapshotRepository: SnapshotRepository,
  private val formatSnapshotTimestampUseCase: FormatSnapshotTimestampUseCase,
  private val comparisonWorkflow: SnapshotComparisonWorkflow
) : ViewModel() {

  private val inputs = MutableStateFlow(SnapshotComparisonInputs())
  private val result = MutableStateFlow<ComparisonResult>(ComparisonResult.Idle)
  internal val comparison = result.asStateFlow()
  private var comparisonJob: Job? = null
  private var receivedIntent = false

  internal fun acceptInitialIntent(): Boolean {
    if (receivedIntent) return false
    receivedIntent = true
    return true
  }

  internal fun selectSnapshot(side: SnapshotComparisonSide, timestamp: Long) {
    select(inputs.value.selectSnapshot(side, timestamp))
  }

  internal fun selectArchive(side: SnapshotComparisonSide, uri: Uri) {
    select(inputs.value.selectArchive(side, uri))
  }

  private fun select(next: SnapshotComparisonInputs) {
    if (inputs.value == next) return
    comparisonJob?.cancel()
    result.value = ComparisonResult.Idle
    inputs.value = next
  }

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  internal fun dashboard(labels: ComparisonDashboardLabels): Flow<ComparisonDashboardState> = inputs.flatMapLatest { selected ->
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
      Timber.w(error)
      emit(0)
    }
  }

  internal fun compare(iconSize: Int) {
    comparisonJob?.cancel()
    if (!inputs.value.canCompare) {
      result.value = ComparisonResult.Failed(false)
      return
    }
    result.value = ComparisonResult.Loading
    comparisonJob = viewModelScope.launch {
      if (inputs.value.hasArchiveInput) {
        val next = compareOnce(iconSize)
        ensureActive()
        result.value = next
        return@launch
      }
      SnapshotDiffCache.inputRevisions.collectLatest { revision ->
        result.value = ComparisonResult.Loading
        val next = compareOnce(iconSize)
        SnapshotDiffCache.exclusive {
          currentCoroutineContext().ensureActive()
          if (revision == SnapshotDiffCache.inputRevisions.value) result.value = next
        }
      }
    }
  }

  private suspend fun compareOnce(iconSize: Int): ComparisonResult = runCatching {
    when (val action = buildCompareAction(iconSize)) {
      is CompareAction.Invalid -> ComparisonResult.Failed(action.hasNotEnoughStorageSpace)
      is CompareAction.Ready -> evaluate(action.plan)
    }
  }.getOrElseRecoverable {
    Timber.w(it)
    ComparisonResult.Failed(false)
  }

  private suspend fun evaluate(plan: SnapshotComparisonPlan): ComparisonResult = withContext(Dispatchers.IO) {
    val rows = when (plan) {
      is SnapshotComparisonPlan.ArchivePair -> return@withContext ComparisonResult.PairReady(plan)
      is SnapshotComparisonPlan.TimestampRange -> compareSnapshotDiffs(plan.previousTimestamp, plan.currentTimestamp, onProgress = {})
      is SnapshotComparisonPlan.SnapshotLists -> compareSnapshotDiffs.compareLists(plan.lists.left, plan.lists.right)
    }
    if (rows == null) ComparisonResult.Failed(false) else ComparisonResult.Rows(rows.sortedByDescending { it.updateTime })
  }

  internal fun dismiss(expected: ComparisonResult) {
    if (result.compareAndSet(expected, ComparisonResult.Idle)) comparisonJob?.cancel()
  }

  internal fun confirm(expected: ComparisonResult.PairReady) {
    result.compareAndSet(expected, ComparisonResult.PairReady(expected.plan.copy(requiresDifferentPackageConfirmation = false)))
  }

  internal sealed interface ComparisonResult {
    data object Idle : ComparisonResult
    data object Loading : ComparisonResult
    class Rows(val items: List<SnapshotDiffItem>) : ComparisonResult
    class PairReady(val plan: SnapshotComparisonPlan.ArchivePair) : ComparisonResult
    class Failed(val insufficientSpace: Boolean) : ComparisonResult
  }

  suspend fun buildCompareAction(iconSize: Int): CompareAction {
    val currentInputs = inputs.value
    return withContext(Dispatchers.IO) {
      val archives = if (currentInputs.hasArchiveInput) {
        comparisonWorkflow.prepareArchives(currentInputs, iconSize)
      } else {
        null
      }
      val plan = comparisonWorkflow.buildPlan(currentInputs, archives?.leftArchive, archives?.rightArchive)
      val insufficientSpace = archives?.hasNotEnoughStorageSpace == true
      if (plan == null) {
        CompareAction.Invalid(insufficientSpace)
      } else {
        CompareAction.Ready(plan, insufficientSpace)
      }
    }
  }

  fun buildSnapshotPairDiff(left: SnapshotItem, right: SnapshotItem): SnapshotDiffItem {
    return comparisonWorkflow.buildPairDiff(left, right)
  }

  sealed interface CompareAction {
    val hasNotEnoughStorageSpace: Boolean

    data class Invalid(
      override val hasNotEnoughStorageSpace: Boolean
    ) : CompareAction

    data class Ready(
      val plan: SnapshotComparisonPlan,
      override val hasNotEnoughStorageSpace: Boolean
    ) : CompareAction
  }
}
