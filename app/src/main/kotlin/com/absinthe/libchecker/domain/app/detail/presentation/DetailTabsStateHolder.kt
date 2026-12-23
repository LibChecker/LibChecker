package com.absinthe.libchecker.domain.app.detail.presentation

import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.DEX
import com.absinthe.libchecker.annotation.METADATA
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PERMISSION
import com.absinthe.libchecker.annotation.SIGNATURES
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.annotation.isComponentType
import com.absinthe.libchecker.constant.Constants.MULTI_ARCH
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.app.detail.navigation.DetailLocationRequest
import com.absinthe.libchecker.domain.app.detail.navigation.DetailScrollAnchor
import com.absinthe.libchecker.domain.app.detail.navigation.DetailTabNavigation
import com.absinthe.libchecker.domain.app.detail.navigation.STATIC_LIBRARY_POSITION
import com.absinthe.libchecker.domain.app.detail.presentation.DetailLoadJobsState.Key
import com.absinthe.libchecker.domain.app.detail.presentation.content.DetailContentLoader
import com.absinthe.libchecker.domain.app.detail.presentation.content.SdkGroupingSource
import com.absinthe.libchecker.domain.app.detail.trace.TRACE_DETAIL_NATIVE_SET_ITEMS
import com.absinthe.libchecker.domain.rules.RuleRevision
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.rules.ruleChanges
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.ABI_STRING_MAP
import com.absinthe.libchecker.utils.traceSuspendSection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DetailTabsUiState(
  val session: Int = 0,
  val types: List<Int> = emptyList(),
  val navigation: DetailTabNavigation = DetailTabNavigation(),
  val hasDeniedPermissions: Boolean = false,
  val hasStatic: Boolean? = null,
  val abis: List<String> = emptyList(),
  val selectedAbi: String? = null
) {
  // A requested static tab may not exist yet. Chrome follows the visible page.
  val selectedType get() = navigation.selectedType?.takeIf { it in types } ?: types.firstOrNull()
}

class DetailTabUiState internal constructor(
  val rows: List<LibStringItemChip>,
  val filter: DetailFilterState,
  val colors: Map<String, Int>,
  val status: Status,
  val emptyMessage: Int,
  val isCurrent: () -> Boolean
) {
  enum class Status { LOADING, READY, FAILED }
  val ready get() = status == Status.READY
  val hasGroups = rows.firstOrNull()?.group != null
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DetailTabsStateHolder internal constructor(
  private var analysis: DetailAnalysisSession,
  private var loader: DetailContentLoader,
  private val filters: DetailFilterController,
  private val ruleSettings: RuleSettingsRepository
) {
  private val scope get() = analysis.scope
  private val pkg get() = analysis.packageState
  private val features get() = analysis.featureState
  internal val content get() = loader.contentState
  private val mutableState = MutableStateFlow(DetailTabsUiState())
  val state = mutableState.asStateFlow()
  val session get() = state.value.session
  internal val processes = state.map { content }.distinctUntilChanged().flatMapLatest { it.processesMap }

  // Scroll changes are view bookkeeping, not new list projections.
  internal val anchors = mutableMapOf<Int, DetailScrollAnchor>()
  private var nativeRowsRequested = false
  private var observations: Job? = null
  private val pages = mutableMapOf<Pair<Key, Int>, DetailTabUiState>()

  internal fun startAnalysis(analysis: DetailAnalysisSession) {
    this.analysis = analysis
    reset()
  }

  fun reset(restored: DetailFilterState? = null, abi: String? = null, navigation: DetailTabNavigation = DetailTabNavigation()) {
    observations?.cancel()
    observations = null
    loader = loader.replace()
    nativeRowsRequested = false
    anchors.clear()
    pages.clear()
    mutableState.value = DetailTabsUiState(session + 1, selectedAbi = abi, navigation = navigation)
    filters.reset(restored)
  }

  internal fun restorePage(restored: DetailFilterState?, abi: String?, navigation: DetailTabNavigation) {
    check(observations == null)
    mutableState.update { it.copy(selectedAbi = abi, navigation = navigation) }
    filters.reset(restored)
  }

  fun bind(packageName: String, types: List<Int>, harmony: Boolean) {
    // A recreated host attaches its views to the running analysis. Mode changes call reset first.
    if (observations?.isActive == true) return
    mutableState.update { it.copy(types = types, navigation = it.navigation.resolve(types, staticPending = true)) }
    // Snapshot the revision before starting any reads. The first asynchronous emission
    // can already be a different catalog, so dropping it unconditionally is unsafe.
    var revision = RuleRevision(ruleSettings.preferredRuleLanguage, ruleSettings.activeRuleVersion.value)
    observations = scope.launch {
      // Start the shared read on selection, without waiting for the pager to resume the view.
      if (!harmony) {
        launch {
          state.first { it.selectedType?.let(::isComponentType) == true }
          ensureLoaded(Key.COMPONENTS)
        }
      }
      launch {
        ruleSettings.ruleChanges.collect { current ->
          if (current != revision) {
            revision = current
            loader.refreshRules(scope)
          }
        }
      }
      launch {
        combine(content.staticLibItems, loader.failures) { items, errors ->
          items?.isNotEmpty() ?: false.takeIf { Key.STATIC_LIBS in errors }
        }.filterNotNull().distinctUntilChanged().collect { present ->
          mutableState.update { current ->
            val available = if (present) types.toMutableList().apply { add(STATIC_LIBRARY_POSITION.coerceAtMost(size), STATIC) } else types
            current.copy(types = available, hasStatic = present, navigation = current.navigation.resolve(available, staticPending = false))
          }
        }
      }
      launch {
        // A repaired split may add libraries without changing the ABI names.
        content.nativeLibraries.filterNotNull().collect { libraries ->
          val tabs = libraries.itemsByAbi.keys.toList()
          val abi = features.abiBundleStateFlow.value?.abi
          val preferred = state.value.selectedAbi?.takeIf { it in tabs }
            ?: abi?.let { ABI_STRING_MAP[it % MULTI_ARCH] }?.takeIf { it in tabs }
            ?: tabs.firstOrNull()
          mutableState.update { it.copy(abis = tabs, selectedAbi = null) }
          if (preferred != null) selectAbi(preferred)
        }
      }
      // Permissions are already loaded for the header. Prepare their first projection before the pager lays out.
      if (PERMISSION in types) {
        launch { page(PERMISSION, ability = false, owner = session).first { it.status != DetailTabUiState.Status.LOADING } }
      }
      launch {
        content.permissionsItems.filterNotNull().collect { items ->
          val denied = items.any { it.item.size == 0L }
          mutableState.update { it.copy(hasDeniedPermissions = denied) }
          if (filters.state.value.onlyNotGranted && !denied) filters.select(PERMISSION, null)
        }
      }
    }
    loader.probeStatic(scope, pkg)
    if (harmony) loader.initAbilities(scope, packageName)
    // Both ELF alignment and Live Update feed the header even when another page opens first.
    loader.initSoAnalysisData(scope, features, pkg)
    loader.initPermissionData(scope, features, pkg)
  }

  fun select(type: Int) = navigate(type) { it.select(type) }

  fun locate(type: Int, name: String) = navigate(type) { it.locate(type, name) }

  private fun navigate(type: Int, change: (DetailTabNavigation) -> DetailTabNavigation) {
    mutableState.update { current ->
      // Before binding, queue by type. Discovery resolves unavailable destinations.
      if (current.types.isEmpty() || type in current.types || (type == STATIC && current.hasStatic == null)) {
        current.copy(navigation = change(current.navigation))
      } else {
        current
      }
    }
  }

  fun location(type: Int, owner: Int) = state.takeWhile { it.session == owner }.map {
    val nav = it.navigation
    nav.pending.takeIf { nav.selectedType == type } to nav.highlights[type]
  }.distinctUntilChanged()

  fun completeLocation(owner: Int, type: Int, request: DetailLocationRequest, found: Boolean): Boolean {
    val current = state.value
    if (current.session != owner) return false
    val next = current.navigation.complete(type, request, found)
    return next !== current.navigation && mutableState.compareAndSet(current, current.copy(navigation = next))
  }

  fun selectAbi(tab: String) {
    if (tab !in state.value.abis || tab == state.value.selectedAbi) return
    if (nativeRowsRequested) loader.loadSoAnalysisData(scope, pkg, tab)
    mutableState.update { it.copy(selectedAbi = tab) }
  }

  internal fun initialPermissionPage(): DetailTabUiState? = pages[Key.PERMISSIONS to PERMISSION]?.takeIf { it.isCurrent() }

  // Only resumed pages keep collecting. Cache at most one projection per page in this session.
  fun page(type: Int, ability: Boolean, owner: Int): Flow<DetailTabUiState> {
    val loader = this.loader
    val content = loader.contentState
    // Harmony abilities reuse Android component type numbers.
    val (key, items) = when {
      ability -> Key.ABILITIES to content.abilitiesMap[type]
      type == NATIVE -> Key.NATIVE_LIBS to content.nativeLibItems
      type == STATIC -> Key.STATIC_LIBS to content.staticLibItems
      type == METADATA -> Key.METADATA to content.metaDataItems
      type == PERMISSION -> Key.PERMISSIONS to content.permissionsItems
      type == SIGNATURES -> Key.SIGNATURES to null
      type == DEX -> Key.DEX to content.dexLibItems
      else -> Key.COMPONENTS to content.componentsMap[type]
    }
    val id = key to type
    val source = items ?: content.signatures
    val grouping = when (key) {
      Key.COMPONENTS -> loader.componentGroups
      Key.NATIVE_LIBS -> loader.nativeGroups
      else -> null
    }
    fun failed() = key in loader.failures.value || (type == NATIVE && Key.NATIVE_CHIPS in loader.failures.value)
    fun currentFilter() = filters.state.value.forTab(type)
    return state.map { it.session }.distinctUntilChanged().transformLatest<Int, DetailTabUiState?> { current ->
      if (current != owner) {
        // Terminate obsolete collectors so they release their captured content and resolver.
        emit(null)
        return@transformLatest
      }
      ensureLoaded(key)
      val changes = if (grouping == null) source else combine(source, grouping) { _, _ -> Unit }
      combine(changes, filters.state.map { it.forTab(type) }.distinctUntilChanged(), loader.failures) { _, _, _ -> Unit }
        .collectLatest {
          if (owner != session) return@collectLatest
          val cached = pages[id]
          if (cached != null && cached.isCurrent()) {
            emit(cached)
            return@collectLatest
          }
          val raw = source.value
          val signatures = if (key == Key.SIGNATURES) content.signatures.value else null
          val input = items?.value ?: signatures?.items
          val filter = currentFilter()
          val error = failed()
          val colors = if (key == Key.COMPONENTS) content.processesMap.value else emptyMap()
          if (input != null && key == Key.COMPONENTS && filter.process != null && filter.process !in colors) {
            filters.select(type, null)
            return@collectLatest
          }
          val groups = grouping?.value.takeIf { filter.sortMode == MODE_SORT_BY_SDK }
          val (rows, cacheable) = if (groups != null && type == NATIVE) {
            analysis.read { project(input.orEmpty(), type, filter, groups) }
          } else {
            project(input.orEmpty(), type, filter, groups)
          }
          val status = when {
            error -> DetailTabUiState.Status.FAILED
            input == null -> DetailTabUiState.Status.LOADING
            else -> DetailTabUiState.Status.READY
          }
          val message = when {
            error -> R.string.detail_tab_load_failed
            input == null -> R.string.loading
            input.isNotEmpty() -> R.string.empty_list
            type == DEX -> R.string.uncharted_territory
            signatures?.verificationUnavailable == true -> R.string.signature_verification_unavailable
            signatures != null -> R.string.signature_no_certificates
            else -> R.string.empty_list
          }
          val page = DetailTabUiState(rows, filter, colors, status, message) {
            owner == session && raw === source.value && filter == currentFilter() && error == failed() &&
              (filter.sortMode != MODE_SORT_BY_SDK || grouping?.value === groups)
          }
          if (page.isCurrent()) {
            if (cacheable) pages[id] = page else pages.remove(id)
            filters.updateCount(type, rows.size)
            emit(page)
          }
        }
    }.takeWhile { it != null }.filterNotNull()
  }

  private fun ensureLoaded(key: Key) {
    if (!pkg.hasPackageInfo()) return
    when (key) {
      Key.NATIVE_LIBS -> ensureNativeRows()
      Key.METADATA -> loader.initMetaDataData(scope, pkg)
      Key.DEX -> loader.initDexData(scope, pkg)
      Key.SIGNATURES -> loader.initSignatures(scope, pkg)
      Key.COMPONENTS -> loader.initComponentsData(scope, pkg)
      else -> Unit // Static, permissions and Harmony are session loads.
    }
  }

  private fun ensureNativeRows() {
    if (Key.NATIVE_LIBS in loader.failures.value || content.nativeLibraries.value?.complete == false) {
      loader.initSoAnalysisData(scope, features, pkg)
    }
    if (nativeRowsRequested && !loader.nativeChipsIncomplete && Key.NATIVE_CHIPS !in loader.failures.value) return
    nativeRowsRequested = true
    val current = state.value
    current.selectedAbi?.takeIf { it in current.abis }?.let { loader.loadSoAnalysisData(scope, pkg, it) }
  }

  private suspend fun project(
    input: List<LibStringItemChip>,
    type: Int,
    filter: DetailFilterState,
    groups: SdkGroupingSource?
  ): Pair<List<LibStringItemChip>, Boolean> {
    if (input.isEmpty()) return emptyList<LibStringItemChip>() to true
    return withContext(groups?.projectionDispatcher ?: Dispatchers.Default) {
      val resolved = groups?.resolve(type, input)
      if (groups != null && resolved == null) {
        // Render the rows without ambiguous merging. The next visit must retry the lookup.
        return@withContext filters.filterAndSort(input, type, filter.copy(sortMode = MODE_SORT_BY_SIZE)) to false
      }
      val items = resolved?.rows?.get(type) ?: input
      val labels = resolved?.otherLabels.orEmpty()
      val rows = if (type == NATIVE) {
        traceSuspendSection(TRACE_DETAIL_NATIVE_SET_ITEMS) {
          if (resolved != null && filter.query.isEmpty()) resolved.nativeGroups else filters.filterAndSort(items, type, filter, labels)
        }
      } else {
        filters.filterAndSort(items, type, filter, labels)
      }
      // File-backed groups must pass the source revision check on every projection.
      rows to (resolved?.complete != false && resolved?.revisions.isNullOrEmpty())
    }
  }
}
