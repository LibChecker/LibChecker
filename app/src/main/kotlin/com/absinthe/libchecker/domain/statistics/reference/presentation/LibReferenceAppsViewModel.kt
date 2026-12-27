package com.absinthe.libchecker.domain.statistics.reference.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.annotation.ACTION
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.domain.app.list.model.AppListRenderState
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListItemViewStatesUseCase
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.statistics.reference.model.resolveReferenceIcon
import com.absinthe.libchecker.domain.statistics.reference.repository.LibReferenceSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetLibReferenceAppsUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.ObserveNativeReferenceAppsUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.ObserveNativeReferenceAppsUseCase.Snapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import timber.log.Timber

@OptIn(ExperimentalCoroutinesApi::class)
internal class LibReferenceAppsViewModel(
  appList: AppListRepository,
  private val getApps: GetLibReferenceAppsUseCase,
  private val buildRows: BuildAppListItemViewStatesUseCase,
  private val settings: LibReferenceSettingsRepository,
  private val rules: RuleCatalog,
  private val nativeApps: ObserveNativeReferenceAppsUseCase
) : ViewModel() {
  // Each new intent owns a request, even when reopening the same reference.
  class Query(
    val name: String,
    @LibType val type: Int,
    val label: String?,
    val packages: List<String>?
  )

  class LiveInputs(val revision: Long, val showSystemApps: Boolean)

  sealed interface State {
    val query: Query

    class Loading(override val query: Query) : State

    class Failed(override val query: Query) : State

    class Ready(
      override val query: Query,
      val apps: GetLibReferenceAppsUseCase.Result,
      val rows: AppListRenderState,
      val inputs: LiveInputs?,
      val native: Snapshot?
    ) : State {
      fun target(packageName: String): Pair<String, Int> = when (query.type) {
        ACTION -> apps.actionTargets[packageName]?.let { it.name to it.type } ?: (packageName to ACTION)

        PROVIDER -> {
          val provider = query.packages?.find { it.startsWith("$packageName|") }?.substringAfter('|')
          (provider ?: query.name) to PROVIDER
        }

        else -> query.name to query.type
      }
    }
  }

  private val state = MutableStateFlow<State?>(null)
  val uiState = state.asStateFlow()

  init {
    viewModelScope.launch {
      state.filterIsInstance<State.Loading>().flatMapLatest { request ->
        val query = request.query
        val source = if (query.type == NATIVE) {
          nativeApps(query.name, query.packages, appList, settings).mapLatest { snapshot ->
            load(query, GetLibReferenceAppsUseCase.Result(snapshot.items, emptyMap()), null, snapshot)
          }
        } else {
          query.packages?.let { encoded ->
            flow<State> {
              val items = appList.getItemsByPackageNames(encoded.mapTo(mutableSetOf()) { it.substringBefore('|') })
              val apps = getApps(GetLibReferenceAppsUseCase.Request(items, query.name, query.type, settings.showSystemApps, knownMatches = true))
              emit(load(query, apps, null))
            }
          } ?: combine(getApps.applicationRevision, settings.showSystemAppsValues, ::LiveInputs).flatMapLatest { inputs ->
            // Retire the membership scan and row construction together.
            getApps.observe(appList.items, query.name, query.type, inputs.showSystemApps)
              .mapLatest { load(query, it, inputs) }
          }
        }
        source.flowOn(Dispatchers.IO)
          .catch { failure ->
            if (failure is CancellationException || failure !is Exception) throw failure
            Timber.w(failure)
            emit(State.Failed(query))
          }
      }.collect { result ->
        // A completed result can already be buffered when any of these inputs changes.
        if (state.value?.query !== result.query) return@collect
        val ready = result as? State.Ready
        if (ready?.native != null && !nativeApps.isCurrent(ready.native.inputs, settings.showSystemApps)) return@collect
        val inputs = ready?.inputs
        if (inputs != null && (inputs.revision != getApps.applicationRevision.value || inputs.showSystemApps != settings.showSystemApps)) return@collect
        state.value = result
      }
    }
  }

  fun open(query: Query) {
    state.value = State.Loading(query)
  }

  class Header(val icon: Int, val unmarked: Boolean)

  suspend fun header(query: Query): Header {
    var complete = true
    val rule = rules.getReferenceRule(query.name, query.type) { complete = false }
    return Header(resolveReferenceIcon(query.name, query.type, rule), query.type == NATIVE && rule == null && complete)
  }

  fun retryNative(name: String) {
    val query = state.value?.query ?: return
    if (query.type == NATIVE && query.name == name) open(query)
  }

  private suspend fun load(query: Query, apps: GetLibReferenceAppsUseCase.Result, inputs: LiveInputs?, native: Snapshot? = null): State {
    val rows = buildRows(BuildAppListItemViewStatesUseCase.Request(apps.items, settings.appListDisplayOptions))
    return State.Ready(query, apps, AppListRenderState(itemViewStates = rows), inputs, native)
  }
}
