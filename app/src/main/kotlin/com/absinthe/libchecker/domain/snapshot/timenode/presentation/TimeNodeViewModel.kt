package com.absinthe.libchecker.domain.snapshot.timenode.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemWithInstalledAppUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.usecase.CompareSnapshotItemsUseCase
import com.absinthe.libchecker.domain.snapshot.display.FormatSnapshotTimestampUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotTimeNodeListDataUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.DeleteSnapshotTimeStampUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.GetSnapshotPackageIconSourcesUseCase
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDropTarget
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import com.absinthe.libchecker.domain.snapshot.timenode.model.DayContribution
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotUpdatedAppItem
import com.absinthe.libchecker.domain.snapshot.timenode.model.TimeNodeBottomSheetState
import com.absinthe.libchecker.domain.snapshot.timenode.model.TimeNodeHeaderState
import com.absinthe.libchecker.domain.snapshot.timenode.model.withAutoRemoveThreshold
import com.absinthe.libchecker.domain.snapshot.timenode.model.withContributionData
import com.absinthe.libchecker.domain.snapshot.timenode.model.withListData
import com.absinthe.libchecker.domain.snapshot.timenode.model.withSelectedTile
import com.absinthe.libchecker.domain.snapshot.timenode.model.withSelectedTimestamp
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.ComputeSnapshotContributionsUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.UpdateSnapshotAutoRemoveThresholdUseCase
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import timber.log.Timber

internal class TimeNodeViewModel(
  private val savedState: SavedStateHandle,
  private val repository: SnapshotRepository,
  private val buildList: BuildSnapshotTimeNodeListDataUseCase,
  private val contributions: ComputeSnapshotContributionsUseCase,
  private val deleteNode: DeleteSnapshotTimeStampUseCase,
  private val retention: UpdateSnapshotAutoRemoveThresholdUseCase,
  private val compareInstalled: CompareSnapshotItemWithInstalledAppUseCase,
  private val compareItems: CompareSnapshotItemsUseCase,
  val iconSources: GetSnapshotPackageIconSourcesUseCase,
  val formatTimestamp: FormatSnapshotTimestampUseCase
) : ViewModel() {
  private val comparisonSide = savedState.get<Boolean>(LEFT_SIDE)
  private val state = MutableStateFlow(
    TimeNodeBottomSheetState(
      title = "",
      header = comparisonSide?.let { TimeNodeHeaderState.AddApk(it) }
        ?: TimeNodeHeaderState.AutoRemove(retention.currentThreshold),
      selectedTimestamp = savedState.get<Long>(SELECTED)?.takeIf { it > 0 },
      selectedDate = savedState.get<Long>(SELECTED_DAY)?.let(LocalDate::fromEpochDays)
    )
  )
  val uiState = state.asStateFlow()
  private var observation: Job? = null

  fun bind(title: String) {
    state.value = state.value.copy(title = title)
    observation?.cancel()
    observation = viewModelScope.launch {
      // Updating legacy representative apps can invalidate the query while building this list.
      SnapshotWrites.revisions.collectLatest { revision ->
        repository.observeTimeStamps().conflate().collect { nodes ->
          runCatching {
            load(nodes, revision)
          }.getOrElseRecoverable { e ->
            Timber.e(e, "Failed to load snapshot history")
            state.value = state.value.copy(updateFailed = true)
          }
        }
      }
    }
  }

  private suspend fun load(nodes: List<TimeStampItem>, revision: String) {
    val list = buildList(nodes)
    val current = state.value
    val selected = current.selectedTimestamp?.takeIf { time -> nodes.any { it.timestamp == time } }
      ?: nodes.firstOrNull()?.timestamp
    val next = current.copy(contributionData = null, selectedDate = null)
      .withSelectedTimestamp(selected)
      .withListData(list.copy(items = list.items.map { it.copy(historyRevision = revision) }))
    publish(
      if (selected == current.selectedTimestamp && current.selectedDate != null) {
        next.copy(selectedDate = current.selectedDate)
      } else {
        next
      }
    )
    if (comparisonSide == null) {
      val data = contributions(nodes)
      state.value = state.value.withContributionData(data)
    }
  }

  private fun publish(next: TimeNodeBottomSheetState) {
    savedState[SELECTED] = next.selectedTimestamp
    savedState[SELECTED_DAY] = next.selectedDate?.toEpochDays()
    state.value = next
  }

  fun select(timestamp: Long) = publish(state.value.withSelectedTimestamp(timestamp))

  fun selectTile(day: DayContribution) = publish(state.value.withSelectedTile(day))

  fun disableRetention() = update {
    retention.disable()
    false
  }

  fun retainLatest(threshold: Int) = update {
    retention.enableAndRetainLatest(threshold)
    false
  }

  fun delete(target: SnapshotDropTarget) = update { deleteNode(target).remainingTimeStamps.isEmpty() }

  private fun update(closeAfter: suspend () -> Boolean) {
    if (state.value.updating) return
    state.value = state.value.copy(updating = true)
    viewModelScope.launch {
      try {
        runCatching {
          val close = withContext(Dispatchers.IO) { closeAfter() }
          state.value = state.value.copy(closeRequested = close)
        }.getOrElseRecoverable { e ->
          Timber.e(e, "Failed to update snapshot history")
          state.value = state.value.copy(updateFailed = true)
        }
      } finally {
        state.value = state.value.withAutoRemoveThreshold(retention.currentThreshold).copy(updating = false)
      }
    }
  }

  fun acknowledgeFailure() {
    state.value = state.value.copy(updateFailed = false)
  }

  suspend fun diffFor(app: SnapshotUpdatedAppItem): SnapshotDiffItem? = withContext(Dispatchers.IO) {
    val displayed = state.value
    val history = displayed.listData.items.firstOrNull()?.historyRevision
    // A popup can outlive the contribution data from which it was opened.
    if (displayed.contributionData?.days?.values?.none { day -> day.updatedApps.any { it === app } } == true) return@withContext null
    val previous = app.previousSnapshotTimestamp
    val current = app.currentSnapshotTimestamp
    val (revision, rows, tracked) = SnapshotDiffCache.exclusive {
      val pair = current?.let { repository.getSnapshotPair(previous, it, app.packageName) }
      val names = if (pair == null) emptySet() else repository.getTrackItems().mapTo(mutableSetOf()) { it.packageName }
      Triple(SnapshotDiffCache.inputRevisions.value, pair, names)
    }
    // PackageManager queries and JSON decoding must not hold the lock.
    val diff = if (rows == null || (rows.first == null && rows.second == null)) {
      previous?.let { compareInstalled(it, app.packageName) }
    } else {
      compareItems(rows.first, rows.second, tracked)
    }
    SnapshotDiffCache.exclusive {
      diff.takeIf { revision == SnapshotDiffCache.inputRevisions.value && (history == null || history == SnapshotWrites.revisions.value) }
    }
  }

  companion object {
    const val LEFT_SIDE = "leftSide"
    const val SELECTED = "EXTRA_SELECTED_TIMESTAMP"
    private const val SELECTED_DAY = "selectedDay"
  }
}
