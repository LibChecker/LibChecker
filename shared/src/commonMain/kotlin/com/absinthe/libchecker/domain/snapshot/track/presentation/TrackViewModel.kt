package com.absinthe.libchecker.domain.snapshot.track.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.diagnostics.SharedDiagnostics
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import com.absinthe.libchecker.domain.snapshot.track.model.TrackedAppListItem
import com.absinthe.libchecker.domain.snapshot.track.repository.SnapshotTracking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TrackViewModel(
  private val tracking: SnapshotTracking
) : ViewModel() {

  private val _uiState = MutableStateFlow(TrackListUiState())
  val uiState = _uiState.asStateFlow()

  private var loadJob: Job? = null
  private var allItems = emptyList<TrackedAppListItem>()
  private var query = ""

  fun loadTrackList() {
    if (loadJob?.isActive == true) {
      return
    }

    loadJob = viewModelScope.launch {
      val apps = runCatching {
        withContext(Dispatchers.IO) { tracking.getItems() }
      }.getOrElse { e ->
        if (e !is PackageListLoadException) throw e
        SharedDiagnostics.sink?.warn(e)
        _uiState.value = _uiState.value.copy(isLoading = false, loadFailed = true)
        return@launch
      }
      // A database restore can replace the entire tracked set while this screen is retained.
      // Keep the installed labels and the current search, and only read the changed switches.
      tracking.revisions.collectLatest {
        val tracked = tracking.trackedPackages()
        fun applySwitches(items: List<TrackedAppListItem>) = items.map { app ->
          val checked = app.packageName in tracked
          if (checked == app.switchState) app else app.copy(switchState = checked)
        }

        val firstLoad = allItems.isEmpty()
        allItems = applySwitches(apps)
        _uiState.value = TrackListUiState(
          items = if (firstLoad) filterTrackItems(allItems, query) else applySwitches(_uiState.value.items),
          isLoading = false,
          isSearchVisible = true
        )
      }
    }
  }

  fun setQuery(query: String) {
    this.query = query
    _uiState.value = _uiState.value.copy(
      items = filterTrackItems(allItems, query)
    )
  }

  fun setPackageTracked(packageName: String, tracked: Boolean) {
    viewModelScope.launch {
      tracking.setPackageTracked(packageName, tracked)
    }
  }

  private fun filterTrackItems(
    items: List<TrackedAppListItem>,
    query: String
  ): List<TrackedAppListItem> {
    return items.asSequence()
      .filter {
        it.label.contains(query, ignoreCase = true) || it.packageName.contains(query)
      }
      .sortedByDescending { it.switchState }
      .toList()
  }
}

data class TrackListUiState(
  val items: List<TrackedAppListItem> = emptyList(),
  val isLoading: Boolean = true,
  val loadFailed: Boolean = false,
  val isSearchVisible: Boolean = false
)
