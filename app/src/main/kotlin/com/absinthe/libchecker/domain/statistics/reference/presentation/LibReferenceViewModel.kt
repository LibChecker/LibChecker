package com.absinthe.libchecker.domain.statistics.reference.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.annotation.ACTION
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.constant.options.LibReferenceOptions
import com.absinthe.libchecker.constant.options.withOption
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.model.AppListItemViewState
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListItemViewStatesUseCase
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.model.LibReference
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceLoadingState
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceSearchLabels
import com.absinthe.libchecker.domain.statistics.reference.model.matchesSearchQuery
import com.absinthe.libchecker.domain.statistics.reference.model.resolveReferenceIcon
import com.absinthe.libchecker.domain.statistics.reference.repository.LibReferenceSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.usecase.BuildLibReferenceDetailDialogRequestUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.GetLibReferenceAppsUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.LibReferenceDetailDialogRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LibReferenceViewModel(
  private val savedState: SavedStateHandle,
  private val ruleCatalog: RuleCatalog,
  appListRepository: AppListRepository,
  private val buildAppListItemViewStatesUseCase: BuildAppListItemViewStatesUseCase,
  private val getLibReferenceAppsUseCase: GetLibReferenceAppsUseCase,
  private val buildLibReferenceDetailDialogRequestUseCase: BuildLibReferenceDetailDialogRequestUseCase,
  private val libReferenceSettingsRepository: LibReferenceSettingsRepository,
  libReferenceComputationControllerFactory: LibReferenceComputationController.Factory,
  private val ruleSettings: RuleSettingsRepository
) : ViewModel() {

  private val _libRefListFlow = MutableSharedFlow<List<LCItem>>()
  val libRefListFlow = _libRefListFlow.asSharedFlow()
  private val dbItemsFlow: Flow<List<LCItem>> = appListRepository.items
  private val state = MutableStateFlow(
    LibReferenceUiState(libReferenceSettingsRepository.treemapEnabled, libReferenceSettingsRepository.colorfulRuleIcon)
  )
  internal val uiState = state.asStateFlow()
  private val libReferenceComputationController =
    libReferenceComputationControllerFactory.create(viewModelScope) { loading ->
      state.update {
        if (loading == LibReferenceLoadingState.Failed) {
          it.copy(loading = loading, searching = false, rows = null)
        } else {
          it.copy(loading = loading)
        }
      }
    }
  private var sourceRows: List<LibReference>? = null
  private val references = libReferenceComputationController.libReference
  private var observedThreshold = libReferenceSettingsRepository.threshold
  private var observedShowSystemApps = libReferenceSettingsRepository.showSystemApps
  val thresholdChanges = libReferenceSettingsRepository.thresholdValues.filter { threshold ->
    val changed = threshold != observedThreshold
    observedThreshold = threshold
    changed
  }.shareIn(viewModelScope, SharingStarted.WhileSubscribed(), replay = 0)
  val showSystemAppsChanges = libReferenceSettingsRepository.showSystemAppsValues.filter { enabled ->
    val changed = enabled != observedShowSystemApps
    observedShowSystemApps = enabled
    changed
  }.shareIn(viewModelScope, SharingStarted.WhileSubscribed(), replay = 0)

  var pinchHintShown: Boolean
    get() = libReferenceSettingsRepository.pinchHintShown
    set(value) {
      libReferenceSettingsRepository.pinchHintShown = value
    }

  var treemapEnabled: Boolean
    get() = state.value.treemap
    set(value) {
      libReferenceSettingsRepository.treemapEnabled = value
      state.update { it.copy(treemap = value) }
    }

  val colorfulRuleIcon: Boolean
    get() = state.value.colorfulRuleIcon

  private var hasRequestedInitialCompute = false
  private var deferredReferenceWork: DeferredReferenceWork? = null
  private var deferredReferenceWorkNeedsLoading = false
  val searchQuery = savedState.getStateFlow("query", "")
  private var searchLabels = LibReferenceSearchLabels()
  private val easterEgg = MutableSharedFlow<Unit>()
  val showEasterEgg = easterEgg.asSharedFlow()
  private var filterJob: Job? = null

  init {
    viewModelScope.launch {
      libReferenceSettingsRepository.colorfulRuleIconValues.collect { enabled ->
        state.update { it.copy(colorfulRuleIcon = enabled) }
      }
    }
    viewModelScope.launch {
      // A null emission starts a scan, not an empty result. Silent scans keep the visible snapshot searchable.
      combine(references, ruleSettings.ruleLanguage) { rows, _ -> rows }.filterNotNull().collect { rows ->
        if (rows !== references.value) return@collect
        sourceRows = rows.map { reference ->
          if (reference.rule == null) return@map reference
          reference.copy(rule = ruleCatalog.getReferenceRule(reference.libName, reference.type))
        }
        state.update { current -> current.copy(loading = null) }
        filterReferences(fromEdit = false)
      }
    }
  }

  private var savedThreshold: Int
    get() = libReferenceComputationController.savedThreshold
    set(value) {
      libReferenceComputationController.savedThreshold = value
    }

  private var actionTargets: Map<String, GetLibReferenceAppsUseCase.ActionTarget> = emptyMap()

  fun requestComputeReference(
    isVisible: Boolean,
    needShowLoading: Boolean
  ): ReferenceWorkPlan? {
    if (!isVisible) {
      deferReferenceWork(DeferredReferenceWork.COMPUTE, needShowLoading)
      return null
    }
    return startReferenceWork(DeferredReferenceWork.COMPUTE, needShowLoading)
  }

  fun requestMatchRules(
    isVisible: Boolean,
    needShowLoading: Boolean
  ): ReferenceWorkPlan? {
    if (!isVisible) {
      deferReferenceWork(DeferredReferenceWork.MATCH, needShowLoading)
      return null
    }
    return startReferenceWork(DeferredReferenceWork.MATCH, needShowLoading)
  }

  fun onReferencePageVisible(hasDisplayedReferences: Boolean): ReferenceWorkPlan? {
    if (!hasRequestedInitialCompute && !hasDisplayedReferences) {
      return startReferenceWork(DeferredReferenceWork.COMPUTE, true)
    }

    val work = deferredReferenceWork ?: return null
    val needShowLoading = deferredReferenceWorkNeedsLoading || !hasDisplayedReferences
    deferredReferenceWork = null
    deferredReferenceWorkNeedsLoading = false
    return startReferenceWork(work, needShowLoading)
  }

  private fun startReferenceWork(work: DeferredReferenceWork, needShowLoading: Boolean): ReferenceWorkPlan {
    hasRequestedInitialCompute = true
    if (needShowLoading || state.value.loading == LibReferenceLoadingState.Failed) {
      filterJob?.cancel()
      sourceRows = null
      state.update { it.copy(searching = false, rows = null) }
    }
    when (work) {
      DeferredReferenceWork.COMPUTE -> libReferenceComputationController.compute()
      DeferredReferenceWork.MATCH -> libReferenceComputationController.match()
    }
    return ReferenceWorkPlan(shouldShowLoading = needShowLoading)
  }

  fun refreshRef() {
    libReferenceComputationController.refresh()
  }

  fun getLibReferenceOptions(): Int {
    return libReferenceSettingsRepository.options
  }

  fun setLibReferenceOption(option: Int, enabled: Boolean): Int {
    val newOptions = libReferenceSettingsRepository.options.withOption(option, enabled)
    libReferenceSettingsRepository.options = newOptions
    return newOptions
  }

  fun getLibReferenceOptionsString(): String {
    return LibReferenceOptions.getOptionsString(libReferenceSettingsRepository.options)
  }

  fun onThresholdChanged(
    threshold: Int,
    isVisible: Boolean
  ): ReferenceWorkPlan? {
    if (threshold < savedThreshold) {
      val plan = requestMatchRules(
        isVisible = isVisible,
        needShowLoading = true
      )
      savedThreshold = threshold
      return plan
    }
    refreshRef()
    return null
  }

  fun onShowSystemAppsChanged(isVisible: Boolean): ReferenceWorkPlan? {
    return requestComputeReference(
      isVisible = isVisible,
      needShowLoading = true
    )
  }

  fun setData(name: String, @LibType type: Int) = viewModelScope.launch(Dispatchers.IO) {
    dbItemsFlow.collectLatest {
      emitLibReferenceApps(it, name, type)
    }
  }

  fun setData(
    name: String,
    @LibType type: Int,
    packagesList: List<String>
  ) = viewModelScope.launch(Dispatchers.IO) {
    val dbItemsStateFlow = dbItemsFlow.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val dbItems = dbItemsStateFlow.value.takeUnless { it.isNullOrEmpty() }
      ?: dbItemsStateFlow.filterNotNull().first()

    emitLibReferenceApps(dbItems, name, type, packagesList)
  }

  suspend fun buildAppListItemViewStates(items: List<LCItem>): Map<String, AppListItemViewState> {
    return buildAppListItemViewStatesUseCase(
      BuildAppListItemViewStatesUseCase.Request(
        items = items,
        options = libReferenceSettingsRepository.appListDisplayOptions
      )
    )
  }

  fun getActionTarget(packageName: String): Pair<String, Int>? {
    val target = actionTargets[packageName] ?: return null
    return target.name to target.type
  }

  suspend fun buildDetailDialogRequest(
    name: String,
    @LibType type: Int
  ): LibReferenceDetailDialogRequest? {
    return buildLibReferenceDetailDialogRequestUseCase(name, type)
  }

  suspend fun getReferenceIcon(name: String, @LibType type: Int): Int {
    return resolveReferenceIcon(name, type, ruleCatalog.getReferenceRule(name, type))
  }

  fun setSearchLabels(labels: LibReferenceSearchLabels) {
    if (searchLabels == labels) return
    searchLabels = labels
    if (searchQuery.value.isNotEmpty()) filterReferences(fromEdit = false)
  }

  fun onSearchQueryChanged(query: String) {
    if (query == searchQuery.value) return
    savedState["query"] = query
    if (query.equals(EASTER_EGG_QUERY, ignoreCase = true)) {
      viewModelScope.launch { easterEgg.emit(Unit) }
    }
    filterReferences(fromEdit = true)
  }

  private fun filterReferences(fromEdit: Boolean) {
    filterJob?.cancel()
    state.update { it.copy(searching = false, rows = null) }
    val source = sourceRows ?: return
    val query = searchQuery.value
    val labels = searchLabels
    filterJob = viewModelScope.launch {
      if (fromEdit && query.isNotEmpty()) delay(160)
      if (fromEdit) state.update { it.copy(searching = it.loading != LibReferenceLoadingState.Failed) }
      val rows = if (query.isEmpty()) {
        source
      } else {
        withContext(Dispatchers.Default) {
          source.filter { it.matchesSearchQuery(query, labels) }
        }
      }
      val result = LibReferenceUiState.Rows(query, rows)
      state.update {
        if (it.loading == LibReferenceLoadingState.Failed) it else it.copy(searching = false, rows = result)
      }
    }
  }

  private fun deferReferenceWork(work: DeferredReferenceWork, needShowLoading: Boolean) {
    deferredReferenceWork = when {
      work == DeferredReferenceWork.COMPUTE -> DeferredReferenceWork.COMPUTE
      deferredReferenceWork == DeferredReferenceWork.COMPUTE -> DeferredReferenceWork.COMPUTE
      else -> work
    }
    deferredReferenceWorkNeedsLoading = deferredReferenceWorkNeedsLoading || needShowLoading
  }

  private suspend fun emitLibReferenceApps(
    items: List<LCItem>,
    name: String,
    @LibType type: Int,
    packageNames: Collection<String>? = null
  ) {
    val result = getLibReferenceAppsUseCase(
      GetLibReferenceAppsUseCase.Request(
        items = items,
        name = name,
        type = type,
        showSystemApps = libReferenceSettingsRepository.showSystemApps,
        packageNames = packageNames
      )
    )
    actionTargets = result.actionTargets.takeIf { type == ACTION }.orEmpty()
    _libRefListFlow.emit(result.items)
  }

  data class ReferenceWorkPlan(
    val shouldShowLoading: Boolean
  )

  private enum class DeferredReferenceWork {
    COMPUTE,
    MATCH
  }

  private companion object {
    private const val EASTER_EGG_QUERY = "Easter Egg"
  }
}
