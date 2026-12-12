package com.absinthe.libchecker.domain.app.list.presentation

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_REMAINING_ITEM_VIEW_STATES
import com.absinthe.libchecker.domain.app.list.export.ExportAppListUseCase
import com.absinthe.libchecker.domain.app.list.model.AppListRenderState
import com.absinthe.libchecker.domain.app.list.usecase.APP_LIST_PREFETCH_ITEMS
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListItemViewStatesUseCase
import com.absinthe.libchecker.domain.app.list.usecase.GetAppListContentUseCase
import com.absinthe.libchecker.domain.app.model.sameInstalledVersion
import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository
import com.absinthe.libchecker.domain.app.search.HandleAppListSearchCommandUseCase
import com.absinthe.libchecker.domain.app.sync.AppListSnapshots
import com.absinthe.libchecker.utils.traceSuspendSection
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

internal class AppListViewModel(
  private val savedState: SavedStateHandle,
  private val export: suspend (Uri, ExportAppListUseCase.Format) -> Unit,
  private val getAppListContentUseCase: GetAppListContentUseCase,
  private val buildAppListItemViewStatesUseCase: BuildAppListItemViewStatesUseCase,
  private val handleAppListSearchCommandUseCase: HandleAppListSearchCommandUseCase,
  private val appListSettingsRepository: AppListSettingsRepository
) : ViewModel() {

  private var observedOptions = appListSettingsRepository.displayOptions
  val appListDisplayOptionsChanges: Flow<Int> = appListSettingsRepository.displayOptionsValues.mapNotNull { options ->
    val diff = observedOptions xor options
    observedOptions = options
    diff.takeIf { it != 0 }
  }.shareIn(viewModelScope, SharingStarted.WhileSubscribed(), replay = 0)

  val searchQuery = savedState.getStateFlow("query", "")

  // A preparation hint only. RecyclerView still owns scroll restoration.
  var firstVisiblePosition: Int
    get() = savedState["firstVisiblePosition"] ?: 0
    set(value) {
      savedState["firstVisiblePosition"] = value
    }

  var permissionCheckPending: Boolean
    get() = savedState["permissionPending"] ?: false
    set(value) {
      savedState["permissionPending"] = value
    }

  private val state = MutableStateFlow<AppListUiState>(AppListUiState.Loading)
  val uiState = state.asStateFlow()
  private var generation = 0L
  private var updateJob: Job? = null
  private var renderedSnapshot: AppListSnapshots.Snapshot? = null
  private var previousRows = AppListRenderState()
  private var pendingRows: BuildAppListItemViewStatesUseCase.Request? = null
  private val displayed = MutableStateFlow<Long?>(null)
  val displayedGeneration = displayed.asStateFlow()

  private fun cancelPreparation() {
    displayed.value = null
    updateJob?.cancel()
    pendingRows = null
  }

  fun showInitialization(progress: Int) {
    if (state.value !is AppListUiState.Initializing) {
      cancelPreparation()
    }
    state.value = AppListUiState.Initializing(progress)
  }

  fun update(snapshot: AppListSnapshots.Snapshot, debounceSearch: Boolean = false) {
    cancelPreparation()
    val current = state.value as? AppListUiState.Content
    val rendered = renderedSnapshot
    state.value = AppListUiState.Loading
    val id = ++generation
    val query = searchQuery.value
    val position = firstVisiblePosition
    val previous = previousRows
    updateJob = viewModelScope.launch {
      if (debounceSearch) delay(250)
      val (next, deferred) = withContext(Dispatchers.IO) {
        // Only the last display delta is retained. A missed change, partially prepared
        // list or changed filter must use the regular first-frame/deferred path.
        if (current != null && rendered != null && current.preparedCount == current.items.size &&
          current.rows.highlightText == query && current.rows.fallbackDisplayOptions == appListSettingsRepository.displayOptions &&
          snapshot.isDisplayDeltaAfter(rendered)
        ) {
          val affected = current.items.filter { it.packageName in snapshot.display.packages }
          val updates = buildAppListItemViewStatesUseCase(
            BuildAppListItemViewStatesUseCase.Request(affected, current.rows.fallbackDisplayOptions)
          )
          return@withContext AppListUiState.Content(
            generation = id,
            revision = snapshot.revision,
            items = current.items,
            backingPackageNames = current.backingPackageNames,
            rows = current.rows.mergeItemViewStates(updates),
            preparedCount = current.items.size,
            replacements = snapshot.replacements
          ) to null
        }
        when (
          val content = getAppListContentUseCase(
            GetAppListContentUseCase.Request(snapshot.items, query, android.os.Process.is64Bit(), firstVisiblePosition = position)
          )
        ) {
          GetAppListContentUseCase.Result.OnlySelf -> AppListUiState.PermissionRequired to null

          is GetAppListContentUseCase.Result.Content -> {
            val count = content.renderState.itemViewStates.size
            // Reuse visible metadata only for the same package in this snapshot. Replaced
            // packages can have identical Room fields, and must lose their old icon too.
            val pending = content.remainingItems.asSequence().filter { item ->
              val name = item.packageName
              val old = previous.iconFor(name)?.packageInfo ?: return@filter false
              name !in snapshot.replacements && old.sameInstalledVersion(item) && content.packageStateSnapshot.packageInfo(name) === old
            }
            val sameItems = rendered?.items === snapshot.items
            val oldItems = if (sameItems) null else rendered?.items?.associateBy { it.packageName }
            AppListUiState.Content(
              generation = id,
              revision = snapshot.revision,
              items = content.items,
              backingPackageNames = content.backingPackageNames,
              rows = content.renderState.retainPendingRows(previous, pending) { item ->
                sameItems || oldItems?.get(item.packageName) == item
              },
              preparedCount = count,
              replacements = snapshot.replacements
            ) to content.takeIf { it.remainingItems.isNotEmpty() }
          }
        }
      }
      renderedSnapshot = snapshot
      previousRows = (next as? AppListUiState.Content)?.rows ?: AppListRenderState()
      pendingRows = deferred?.let {
        BuildAppListItemViewStatesUseCase.Request(
          it.remainingItems,
          previousRows.fallbackDisplayOptions,
          it.packageStateSnapshot,
          previousRows.pendingIcons,
          sharedRows = ConcurrentHashMap()
        )
      }
      state.value = next
    }
  }

  // Wait for the first layout before competing with it for CPU. Never retain the package map in UI state.
  fun onRowsDisplayed(content: AppListUiState.Content) {
    if (state.value !== content || displayed.value == content.generation) return
    displayed.value = content.generation
    val deferred = pendingRows ?: return
    updateJob = viewModelScope.launch {
      val rows = withContext(Dispatchers.IO) {
        val updates = traceSuspendSection(TRACE_APP_LIST_REMAINING_ITEM_VIEW_STATES) {
          buildAppListItemViewStatesUseCase(deferred)
        }
        content.rows.mergeItemViewStates(updates)
      }
      pendingRows = null
      previousRows = rows
      state.value = content.withRows(rows, content.items.size)
    }
  }

  // A jump must not queue behind the entire deferred pass. Return the published rows
  // directly for prefetch because RecyclerView may still be applying the previous state.
  suspend fun prepareViewport(id: Long, visible: IntRange): AppListRenderState? {
    fun current() = (state.value as? AppListUiState.Content)?.takeIf { displayed.value == id && it.generation == id }
    val initial = current() ?: return null
    val deferred = pendingRows ?: return initial.rows
    val start = maxOf(0, visible.first - APP_LIST_PREFETCH_ITEMS)
    val end = minOf(initial.items.lastIndex, visible.last + APP_LIST_PREFETCH_ITEMS)
    val missing = (start..end).filter { initial.items[it].packageName !in initial.rows.itemViewStates }
    val (onscreen, adjacent) = missing.partition { it in visible }

    suspend fun prepare(positions: List<Int>, skipBusy: Boolean) {
      if (positions.isEmpty() || pendingRows !== deferred) return
      val updates = buildAppListItemViewStatesUseCase(
        deferred.copy(items = positions.map(initial.items::get), skipBusy = skipBusy)
      )
      // Only append to the latest published prefix. The full pass or another
      // generation may have won while this window was being prepared.
      val latest = current() ?: return
      if (pendingRows !== deferred) return
      val rows = latest.rows.appendViewport(latest.items, positions, updates)
      if (rows === latest.rows) return
      val added = rows.itemViewStates.size - latest.rows.itemViewStates.size
      previousRows = rows
      state.value = latest.withRows(rows, latest.preparedCount + added)
    }

    prepare(onscreen, skipBusy = false)
    prepare(adjacent, skipBusy = true)
    return current()?.rows
  }

  fun onSearchQueryChanged(query: String): HandleAppListSearchCommandUseCase.Result? {
    if (searchQuery.value == query) return null
    savedState["query"] = query
    val action = handleAppListSearchCommandUseCase(query)
    if (action is HandleAppListSearchCommandUseCase.Result.DumpAppsInfo) {
      savedState["exportFormat"] = action.format.name
    }
    return action
  }

  fun onExportDestination(uri: Uri?) {
    val name = savedState.remove<String>("exportFormat") ?: return
    if (uri == null) return
    val format = ExportAppListUseCase.Format.entries.firstOrNull { it.name == name } ?: return
    viewModelScope.launch(Dispatchers.IO) {
      runCatching {
        export(uri, format)
      }.onFailure {
        Timber.e(it)
      }
    }
  }
}
