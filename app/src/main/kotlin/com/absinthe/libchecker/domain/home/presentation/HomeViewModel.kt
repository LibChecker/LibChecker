package com.absinthe.libchecker.domain.home.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.domain.app.maintenance.ClearApkCacheUseCase
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class HomeViewModel(
  private val clearApkCacheUseCase: ClearApkCacheUseCase,
  private val savedState: SavedStateHandle
) : ViewModel() {
  private val state = MutableStateFlow(
    HomeNavigationState(
      destination = restoreHomeDestination(savedState["destination"], savedState["page"]),
      restoreSearch = savedState["search"] ?: false
    )
  )
  val navigation = state.asStateFlow()

  fun select(page: HomeDestination) {
    state.value = state.value.select(page)
    savedState["destination"] = page.name
    savedState.remove<Int>("page")
    savedState["search"] = state.value.restoreSearch
  }

  fun saveSearch(expanded: Boolean) {
    state.value = state.value.copy(restoreSearch = expanded)
    savedState["search"] = expanded
  }

  fun showSettingsSubpage(page: SettingsSubpage?) {
    if (state.value.destination == HomeDestination.SETTINGS) state.value = state.value.copy(subpage = page)
  }

  private var clearApkCacheJob: Job? = null

  fun clearApkCache() {
    clearApkCacheJob?.cancel()
    clearApkCacheJob = viewModelScope.launch {
      clearApkCacheUseCase()
    }
  }
}
