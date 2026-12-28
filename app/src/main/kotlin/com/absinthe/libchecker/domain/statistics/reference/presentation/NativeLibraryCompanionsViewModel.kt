package com.absinthe.libchecker.domain.statistics.reference.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.model.AppListRenderState
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListItemViewStatesUseCase
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.model.NativeLibraryCompanion
import com.absinthe.libchecker.domain.statistics.reference.repository.LibReferenceSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetNativeLibraryCompanionsUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetNativeLibraryCompanionsUseCase.Result
import com.absinthe.libchecker.domain.statistics.reference.usecase.ObserveNativeReferenceAppsUseCase.Inputs
import com.absinthe.libchecker.domain.statistics.reference.usecase.ObserveNativeReferenceAppsUseCase.Snapshot
import com.absinthe.libchecker.domain.statistics.reference.usecase.ResolveNativeReferenceItemsUseCase
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

internal class NativeLibraryCompanionsViewModel(
  private val getCompanions: GetNativeLibraryCompanionsUseCase,
  private val appList: AppListRepository,
  private val resolveItems: ResolveNativeReferenceItemsUseCase,
  private val buildRows: BuildAppListItemViewStatesUseCase,
  private val settings: LibReferenceSettingsRepository,
  private val rules: RuleSettingsRepository
) : ViewModel() {
  sealed interface State {
    data class Loading(val progress: Int) : State
    data object Failed : State

    class Ready(
      val inputs: Inputs,
      val result: Result,
      val libraryItems: List<LCItem>,
      val companions: List<NativeLibraryCompanion>,
      val singles: List<NativeLibraryCompanion>?
    ) : State
  }

  class Group(val items: List<LCItem>, val missing: List<String>) {
    val size get() = items.size + missing.size
  }

  class AppGroups(
    val withBoth: Group,
    val libraryOnly: Group,
    val componentOnly: Group,
    val rows: AppListRenderState
  )

  private val state = MutableStateFlow<State>(State.Loading(0))
  val uiState = state.asStateFlow()
  private val includeSingles = MutableStateFlow(false)
  private var scan: Job? = null

  val singlesVisible get() = includeSingles.value

  fun open(name: String, host: Flow<LibReferenceAppsViewModel.State?>) {
    if (scan != null) return
    scan = viewModelScope.launch {
      // Membership owns the scan. The same cohort can receive newer display rows
      // from Room while the scan or a label lookup is still running.
      val snapshots = host.map { (it as? LibReferenceAppsViewModel.State.Ready)?.takeIf { row -> row.query.name == name }?.native }
        .stateIn(this)
      snapshots.distinctUntilChangedBy { it?.membership }
        .collectLatest { snapshot ->
          state.value = State.Loading(0)
          val membership = snapshot?.membership ?: return@collectLatest
          if (!isCurrent(snapshot.inputs)) return@collectLatest
          runCatching {
            val result = getCompanions(membership) { state.value = State.Loading(it) }
            publish(snapshots, result)
          }.getOrElseRecoverable {
            Timber.w(it)
            state.value = State.Failed
          }
        }
    }
  }

  private suspend fun publish(snapshots: StateFlow<Snapshot?>, result: Result) {
    rules.ruleLanguage.distinctUntilChanged().collectLatest {
      val common = getCompanions.label(result.companions)
      var labelled: List<NativeLibraryCompanion>? = null
      includeSingles.collectLatest { show ->
        if (show && labelled == null) labelled = getCompanions.label(result.singles, sort = true)
        snapshots.collect { snapshot ->
          if (snapshot != null && snapshot.membership === result.membership && isCurrent(snapshot.inputs)) {
            state.value = State.Ready(snapshot.inputs, result, snapshot.items, common, if (show) labelled else null)
          }
        }
      }
    }
  }

  fun showSingles(show: Boolean) {
    includeSingles.value = show
  }

  fun isCurrent(inputs: Inputs) = inputs.revision == getCompanions.revision.value && inputs.system == settings.showSystemApps &&
    inputs.version == rules.activeRuleVersion.value

  private suspend fun itemsFor(result: Result, names: Set<String>): List<LCItem> {
    if (names.isEmpty()) return emptyList()
    val stored = runCatching { appList.getItemsByPackageNames(names) }.getOrElseRecoverable {
      Timber.w(it)
      emptyList()
    }
    return resolveItems(result.membership, names, stored)
  }

  suspend fun appGroups(ready: State.Ready, companion: NativeLibraryCompanion): AppGroups = withContext(Dispatchers.IO) {
    val only = companion.libraryOnly
    val libraryItems = ready.libraryItems.filter { it.packageName in companion.withBoth || it.packageName in only }
    val items = libraryItems + itemsFor(ready.result, companion.componentOnly)
    val rows = buildRows(BuildAppListItemViewStatesUseCase.Request(items, settings.appListDisplayOptions))
    val available = items.mapTo(hashSetOf()) { it.packageName }
    fun group(packages: Set<String>) = Group(items.filter { it.packageName in packages }, packages.filterNot { it in available }.sorted())
    AppGroups(group(companion.withBoth), group(only), group(companion.componentOnly), AppListRenderState(itemViewStates = rows))
  }
}
