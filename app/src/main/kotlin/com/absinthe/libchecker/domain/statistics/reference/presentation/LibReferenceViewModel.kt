package com.absinthe.libchecker.domain.statistics.reference.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.constant.options.LibReferenceOptions
import com.absinthe.libchecker.constant.options.withOption
import com.absinthe.libchecker.domain.rules.RuleRevision
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.rules.ruleChanges
import com.absinthe.libchecker.domain.statistics.reference.model.LibReference
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceLoadingState
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceSearchLabels
import com.absinthe.libchecker.domain.statistics.reference.model.matchesSearchQuery
import com.absinthe.libchecker.domain.statistics.reference.repository.LibReferenceSettingsRepository
import com.absinthe.libchecker.domain.statistics.reference.usecase.BuildLibReferenceDetailDialogRequestUseCase
import com.absinthe.libchecker.domain.statistics.reference.usecase.LibReferenceDetailDialogRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LibReferenceViewModel(
  private val savedState: SavedStateHandle,
  private val buildLibReferenceDetailDialogRequestUseCase: BuildLibReferenceDetailDialogRequestUseCase,
  private val libReferenceSettingsRepository: LibReferenceSettingsRepository,
  libReferenceComputationControllerFactory: LibReferenceComputationController.Factory,
  ruleSettings: RuleSettingsRepository
) : ViewModel() {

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
      var revision = RuleRevision(ruleSettings.preferredRuleLanguage, ruleSettings.activeRuleVersion.value)
      ruleSettings.ruleChanges.collect { next ->
        if (next == revision) return@collect
        revision = next
        if (hasRequestedInitialCompute) libReferenceComputationController.invalidateRules()
      }
    }
    viewModelScope.launch {
      // Silent scans keep the visible snapshot searchable until replacement rows arrive.
      references.filterNotNull().collect { result ->
        if (result !== references.value) return@collect
        sourceRows = result.rows
        state.update { current -> current.copy(loading = null) }
        filterReferences(fromEdit = false)
      }
    }
  }

  val applicationRevision = libReferenceComputationController.applicationRevision

  fun refreshChangedApplications() = libReferenceComputationController.refreshChangedApplications()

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

  fun releaseIndex() = libReferenceComputationController.releaseIndex()

  internal fun previewOptions(options: Int?): ReferenceWorkPlan? {
    if (libReferenceComputationController.temporaryOptions == options) return null
    libReferenceComputationController.temporaryOptions = options
    return requestMatchRules(isVisible = options != null, needShowLoading = true)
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

  fun onShowSystemAppsChanged(isVisible: Boolean): ReferenceWorkPlan? {
    return requestMatchRules(
      isVisible = isVisible,
      needShowLoading = true
    )
  }

  suspend fun buildDetailDialogRequest(
    name: String,
    @LibType type: Int
  ): LibReferenceDetailDialogRequest? {
    return buildLibReferenceDetailDialogRequestUseCase(name, type)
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
