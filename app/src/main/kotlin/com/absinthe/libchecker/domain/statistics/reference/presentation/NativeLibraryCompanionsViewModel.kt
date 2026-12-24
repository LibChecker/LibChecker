package com.absinthe.libchecker.domain.statistics.reference.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.model.AppListRenderState
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListItemViewStatesUseCase
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.statistics.reference.model.NativeLibraryCompanion
import com.absinthe.libchecker.domain.statistics.reference.repository.LibReferenceSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetNativeLibraryCompanionsUseCase
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import timber.log.Timber

internal class NativeLibraryCompanionsViewModel(
  private val getCompanions: GetNativeLibraryCompanionsUseCase,
  private val appList: AppListRepository,
  private val buildRows: BuildAppListItemViewStatesUseCase,
  private val settings: LibReferenceSettingsRepository
) : ViewModel() {

  sealed interface State {
    data class Loading(val progress: Int) : State

    data object Failed : State

    data class Ready(val result: GetNativeLibraryCompanionsUseCase.Result) : State
  }

  class AppGroups(
    val withBoth: List<LCItem>,
    val libraryOnly: List<LCItem>,
    val componentOnly: List<LCItem>,
    val rows: AppListRenderState
  )

  private val state = MutableStateFlow<State>(State.Loading(0))
  val uiState = state.asStateFlow()
  private var scan: Job? = null

  fun open(libraryPackages: Set<String>) {
    if (scan != null) return
    scan = viewModelScope.launch {
      state.value = runCatching {
        val request = GetNativeLibraryCompanionsUseCase.Request(libraryPackages, settings.showSystemApps)
        State.Ready(getCompanions(request) { state.value = State.Loading(it) })
      }.getOrElseRecoverable {
        Timber.w(it)
        State.Failed
      }
    }
  }

  fun companion(name: String, @LibType type: Int): NativeLibraryCompanion? = (state.value as? State.Ready)
    ?.result?.companions?.find { it.name == name && it.type == type }

  suspend fun appGroups(companion: NativeLibraryCompanion): AppGroups {
    val items = appList.getItemsByPackageNames(companion.withBoth + companion.libraryOnly + companion.componentOnly)
    val rows = buildRows(BuildAppListItemViewStatesUseCase.Request(items, settings.appListDisplayOptions))
    return AppGroups(
      withBoth = items.filter { it.packageName in companion.withBoth },
      libraryOnly = items.filter { it.packageName in companion.libraryOnly },
      componentOnly = items.filter { it.packageName in companion.componentOnly },
      rows = AppListRenderState(itemViewStates = rows)
    )
  }
}
