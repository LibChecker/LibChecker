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
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
      selectedDate = savedState.get<Long>(SELECTED_DAY)?.let(LocalDate::ofEpochDay)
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
          try {
            load(nodes, revision)
          } catch (e: CancellationException) {
            throw e
          } catch (e: Exception) {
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
    savedState[SELECTED_DAY] = next.selectedDate?.toEpochDay()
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
        val close = withContext(Dispatchers.IO) { closeAfter() }
        state.value = state.value.copy(closeRequested = close)
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        Timber.e(e, "Failed to update snapshot history")
        state.value = state.value.copy(updateFailed = true)
      } finally {
        state.value = state.value.withAutoRemoveThreshold(retention.currentThreshold).copy(updating = false)
      }
    }
  }

  fun acknowledgeFailure() {
    state.value = state.value.copy(updateFailed = false)
  }

  suspend fun diffFor(app: SnapshotUpdatedAppItem): SnapshotDiffItem? = withContext(Dispatchers.IO) {
    val previous = app.previousSnapshotTimestamp
    val current = app.currentSnapshotTimestamp
    if (current == null) return@withContext previous?.let { compareInstalled(it, app.packageName) }
    val before = previous?.let { repository.getSnapshot(it, app.packageName) }
    val after = repository.getSnapshot(current, app.packageName)
    if (before == null && after == null) {
      return@withContext previous?.let { compareInstalled(it, app.packageName) }
    }
    compareItems(before, after, repository.getTrackItems().mapTo(mutableSetOf()) { it.packageName })
  }

  companion object {
    const val LEFT_SIDE = "leftSide"
    const val SELECTED = "EXTRA_SELECTED_TIMESTAMP"
    private const val SELECTED_DAY = "selectedDay"
  }
}
