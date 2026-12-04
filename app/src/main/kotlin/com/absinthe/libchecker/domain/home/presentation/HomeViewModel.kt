package com.absinthe.libchecker.domain.home.presentation

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.annotation.STATUS_INIT_END
import com.absinthe.libchecker.annotation.STATUS_NOT_START
import com.absinthe.libchecker.annotation.STATUS_START_INIT
import com.absinthe.libchecker.annotation.STATUS_START_REQUEST_CHANGE
import com.absinthe.libchecker.annotation.STATUS_START_REQUEST_CHANGE_END
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.list.export.ExportAppListToUriUseCase
import com.absinthe.libchecker.domain.app.list.export.ExportAppListUseCase
import com.absinthe.libchecker.domain.app.list.model.AppListItemViewState
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListItemViewStatesUseCase
import com.absinthe.libchecker.domain.app.list.usecase.BuildAppListUpdatePlanUseCase
import com.absinthe.libchecker.domain.app.list.usecase.GetAppListContentUseCase
import com.absinthe.libchecker.domain.app.list.usecase.GetAppListPackageStatesUseCase
import com.absinthe.libchecker.domain.app.list.usecase.InitializeAppListUseCase
import com.absinthe.libchecker.domain.app.list.usecase.ObserveAppListLoadingUseCase
import com.absinthe.libchecker.domain.app.maintenance.ClearApkCacheUseCase
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.repository.AppListRepository
import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.app.repository.PackageListLoadException
import com.absinthe.libchecker.domain.app.search.HandleAppListSearchCommandUseCase
import com.absinthe.libchecker.domain.app.sync.AppListChangeRequestQueue
import com.absinthe.libchecker.domain.app.sync.SyncAppListChangesUseCase
import com.absinthe.libchecker.services.IWorkerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

class HomeViewModel(
  private val installedAppRepository: InstalledAppRepository,
  private val appListRepository: AppListRepository,
  private val initializeAppListUseCase: InitializeAppListUseCase,
  private val syncAppListChangesUseCase: SyncAppListChangesUseCase,
  private val exportAppListToUriUseCase: ExportAppListToUriUseCase,
  private val getAppListContentUseCase: GetAppListContentUseCase,
  private val buildAppListItemViewStatesUseCase: BuildAppListItemViewStatesUseCase,
  private val buildAppListUpdatePlanUseCase: BuildAppListUpdatePlanUseCase,
  private val handleAppListSearchCommandUseCase: HandleAppListSearchCommandUseCase,
  private val appListSettingsRepository: AppListSettingsRepository,
  private val clearApkCacheUseCase: ClearApkCacheUseCase,
  observeAppListLoadingUseCase: ObserveAppListLoadingUseCase
) : ViewModel() {

  private val snapshots = AppListSnapshots(appListRepository.items, viewModelScope)
  internal val displayItemsFlow = snapshots.displayItems
  internal val latestSnapshot get() = snapshots.latest
  internal fun currentAppItem(row: LCItem) = snapshots.currentItem(row)

  val packageChanges = installedAppRepository.packageChanges
  val appListDisplayOptionsChanges = appListSettingsRepository.displayOptionsChanges

  private val _effect: MutableSharedFlow<Effect> = MutableSharedFlow()
  val effect = _effect.asSharedFlow()

  private val _isRequestChangeRunning = MutableStateFlow(false)
  private val isRequestChangeRunning = _isRequestChangeRunning.asStateFlow()
  val toolbarLoading: Flow<Boolean> = observeAppListLoadingUseCase(isRequestChangeRunning, snapshots.items)

  var appListStatus: Int = STATUS_NOT_START

  private var toolbarSearchMenuState = ToolbarSearchMenuState()
  private var pendingPackagesPermissionCheck = false

  private var hasUserScrolledAppList = false
  private var appListSearchKeyword: String = ""
  private var workerBinder: IWorkerService? = null
  private var pendingFeatureInitializationRequest = false

  private val appListChangeRequestQueue = AppListChangeRequestQueue()

  fun reloadApps() {
    if (appListStatus != STATUS_NOT_START || (initJob?.isActive == false && requestChangeJob?.isActive == false)) {
      Timber.d("reloadApps: ignore, appListStatus: $appListStatus")
      return
    }
    setEffect {
      Effect.ReloadApps()
    }
  }

  fun packageChanged(packageChangeState: PackageChangeState) {
    requestChange(packageChangeState)
    setEffect {
      Effect.PackageChanged(packageChangeState)
    }
  }

  fun connectWorkerBinder(binder: IWorkerService) {
    workerBinder = binder
    if (pendingFeatureInitializationRequest) {
      requestFeatureInitialization()
    }
  }

  fun disconnectWorkerBinder() {
    workerBinder = null
  }

  fun requestFeatureInitialization() {
    val activeBinder = workerBinder ?: run {
      pendingFeatureInitializationRequest = true
      return
    }
    if (appListStatus == STATUS_START_INIT || appListStatus == STATUS_START_REQUEST_CHANGE) {
      pendingFeatureInitializationRequest = true
      return
    }
    pendingFeatureInitializationRequest = false
    runCatching {
      activeBinder.initFeatures()
    }.onFailure {
      Timber.w(it, "requestFeatureInitialization failed")
    }
  }

  private fun updateInitProgress(progress: Int) {
    setEffect {
      Effect.UpdateInitProgress(progress)
    }
  }

  private fun updateAppListStatus(status: Int) {
    setEffect {
      Effect.UpdateAppListStatus(status)
    }
    appListStatus = status
  }

  private fun setEffect(builder: () -> Effect) {
    val newEffect = builder()
    viewModelScope.launch {
      _effect.emit(newEffect)
    }
  }

  suspend fun buildAppListUpdate(
    items: List<LCItem>,
    syncChanged: Boolean,
    isCurrentProcess64Bit: Boolean,
    currentItems: List<LCItem>,
    highlightRefresh: Boolean
  ): AppListUpdate {
    val content = getAppListContentUseCase(
      GetAppListContentUseCase.Request(
        items = items,
        keyword = appListSearchKeyword,
        isCurrentProcess64Bit = isCurrentProcess64Bit
      )
    )
    return when (content) {
      GetAppListContentUseCase.Result.OnlySelf -> AppListUpdate.OnlySelf

      is GetAppListContentUseCase.Result.Content -> {
        AppListUpdate.Content(
          buildAppListUpdatePlanUseCase(
            BuildAppListUpdatePlanUseCase.Request(
              currentItems = currentItems,
              content = content,
              syncChanged = syncChanged,
              highlightRefresh = highlightRefresh,
              hasUserScrolledList = hasUserScrolledAppList
            )
          )
        )
      }
    }
  }

  suspend fun buildAppListItemViewStates(
    items: List<LCItem>,
    packageStateSnapshot: GetAppListPackageStatesUseCase.PackageStateSnapshot? = null
  ): Map<String, AppListItemViewState> {
    return buildAppListItemViewStatesUseCase(
      BuildAppListItemViewStatesUseCase.Request(
        items = items,
        options = appListSettingsRepository.displayOptions,
        packageStateSnapshot = packageStateSnapshot
      )
    )
  }

  fun onAppListUserScrolled() {
    hasUserScrolledAppList = true
  }

  fun onAppListViewCreated() {
    hasUserScrolledAppList = false
  }

  fun setPackagesPermissionCheckPending(pending: Boolean) {
    pendingPackagesPermissionCheck = pending
  }

  fun shouldCheckPackagesPermissionOnResume(): Boolean {
    return pendingPackagesPermissionCheck
  }

  fun onPackagesPermissionResult(isGranted: Boolean): Boolean {
    if (isGranted) {
      pendingPackagesPermissionCheck = false
    }
    return isGranted
  }

  fun saveToolbarSearchMenuState(isExpanded: Boolean, query: String) {
    toolbarSearchMenuState = ToolbarSearchMenuState(
      isExpanded = isExpanded,
      query = if (isExpanded) query else ""
    )
  }

  fun getToolbarSearchMenuState(): ToolbarSearchMenuState {
    return toolbarSearchMenuState
  }

  fun getAppListAdvancedMenuState(): AppListAdvancedMenuState {
    return AppListAdvancedMenuState(
      displayOptions = appListSettingsRepository.displayOptions,
      itemDisplayOptions = appListSettingsRepository.itemDisplayOptions,
      colorfulRuleIcon = appListSettingsRepository.colorfulRuleIcon
    )
  }

  fun setAppListDisplayOptions(options: Int): Int {
    appListSettingsRepository.setDisplayOptions(options)
    return options
  }

  fun setAppListItemDisplayOptions(options: Int): Int {
    appListSettingsRepository.setItemDisplayOptions(options)
    return options
  }

  fun onAppListAdvancedMenuDismissed(displayOptionsDiff: Int) {
    if (displayOptionsDiff > 0) {
      viewModelScope.launch {
        appListSettingsRepository.notifyDisplayOptionsChanged(displayOptionsDiff)
      }
    }
  }

  @Volatile
  var appListInitialized = false
    private set

  private var initJob: Job? = null

  fun initItems() {
    if (initJob?.isActive == true) {
      return
    }
    appListInitialized = false
    initJob = viewModelScope.launch {
      snapshots.beginWrite()
      try {
        appListInitialized = initItemsImpl()
      } finally {
        snapshots.endWrite(appListInitialized)
        initJob = null
      }
      appListChangeRequestQueue.takeDeferred()?.let { request ->
        startChange(request, showLoadingFeedback = false)
      }
    }
  }

  private suspend fun initItemsImpl(): Boolean {
    updateAppListStatus(STATUS_START_INIT)
    try {
      val initialized = withContext(Dispatchers.IO) { initializeAppListUseCase(::updateInitProgress) }
      if (!initialized) return false
    } catch (e: PackageListLoadException) {
      Timber.w(e)
      updateAppListStatus(STATUS_NOT_START)
      setEffect { Effect.PackageListLoadFailed(initializing = true) }
      return false
    }
    updateAppListStatus(STATUS_INIT_END)

    updateAppListStatus(STATUS_NOT_START)
    requestFeatureInitialization()
    return true
  }

  private var requestChangeJob: Job? = null

  fun requestChange(
    packageChangeState: PackageChangeState? = null,
    showLoadingFeedback: Boolean = false
  ) {
    viewModelScope.launch {
      val request = appListChangeRequestQueue.start(
        change = packageChangeState,
        defer = initJob?.isActive == true || appListStatus == STATUS_START_INIT
      ) ?: return@launch
      startChange(request, showLoadingFeedback)
    }
  }

  private fun startChange(request: AppListChangeRequestQueue.ChangeRequest, showLoadingFeedback: Boolean) {
    requestChangeJob?.cancel()
    requestChangeJob = requestChangeImpl(request, showLoadingFeedback)
  }

  private fun requestChangeImpl(
    changeRequest: AppListChangeRequestQueue.ChangeRequest,
    showLoadingFeedback: Boolean
  ) = viewModelScope.launch(Dispatchers.IO) {
    val loadingStartedAt = System.currentTimeMillis()
    if (showLoadingFeedback) {
      _isRequestChangeRunning.value = true
    }
    if (!appListRepository.hasItems()) {
      if (appListChangeRequestQueue.isCurrent(changeRequest)) {
        _isRequestChangeRunning.value = false
        updateAppListStatus(STATUS_NOT_START)
        requestChangeJob = null
      }
      return@launch
    }

    _isRequestChangeRunning.value = true
    updateAppListStatus(STATUS_START_REQUEST_CHANGE)

    snapshots.beginWrite()
    var changed = false
    try {
      val syncRequest = appListChangeRequestQueue.buildSyncRequest(changeRequest) ?: return@launch

      val syncResult = syncAppListChangesUseCase(syncRequest)
      if (syncResult == SyncAppListChangesUseCase.Result.Canceled) {
        return@launch
      }

      appListChangeRequestQueue.consumeSyncedRequest(changeRequest)

      changed = syncResult == SyncAppListChangesUseCase.Result.Changed

      updateAppListStatus(STATUS_START_REQUEST_CHANGE_END)
    } catch (e: PackageListLoadException) {
      Timber.w(e)
      setEffect { Effect.PackageListLoadFailed(initializing = false) }
    } finally {
      snapshots.endWrite(changed)
      if (appListChangeRequestQueue.isCurrent(changeRequest)) {
        if (showLoadingFeedback) {
          delayManualRefreshLoadingFeedback(loadingStartedAt)
        }
        if (!appListChangeRequestQueue.isCurrent(changeRequest)) {
          return@launch
        }
        updateAppListStatus(STATUS_NOT_START)
        _isRequestChangeRunning.value = false
        requestChangeJob = null
        requestFeatureInitialization()
      }
    }
  }

  private suspend fun delayManualRefreshLoadingFeedback(startedAt: Long) {
    val remaining = MANUAL_REFRESH_LOADING_MIN_DURATION_MS - (System.currentTimeMillis() - startedAt)
    if (remaining > 0L) {
      delay(remaining)
    }
  }

  private var clearApkCacheJob: Job? = null

  fun clearApkCache() {
    clearApkCacheJob?.cancel()
    clearApkCacheJob = viewModelScope.launch {
      clearApkCacheUseCase()
    }
  }

  fun onAppListSearchQueryChanged(query: String): AppListSearchQueryChange {
    if (appListSearchKeyword == query) {
      return AppListSearchQueryChange(
        shouldRefreshItems = false,
        action = AppListSearchCommandAction.None
      )
    }
    appListSearchKeyword = query
    return AppListSearchQueryChange(
      shouldRefreshItems = true,
      action = handleAppListSearchQuery(query)
    )
  }

  fun getAppListSearchQuery(): String {
    return appListSearchKeyword
  }

  private fun handleAppListSearchQuery(query: String): AppListSearchCommandAction {
    return when (val result = handleAppListSearchCommandUseCase(query)) {
      HandleAppListSearchCommandUseCase.Result.None -> AppListSearchCommandAction.None

      HandleAppListSearchCommandUseCase.Result.EasterEgg -> AppListSearchCommandAction.EasterEgg

      HandleAppListSearchCommandUseCase.Result.DebugModeEnabled -> AppListSearchCommandAction.DebugModeEnabled

      HandleAppListSearchCommandUseCase.Result.UserModeEnabled -> AppListSearchCommandAction.UserModeEnabled

      is HandleAppListSearchCommandUseCase.Result.DumpAppsInfo -> {
        AppListSearchCommandAction.DumpAppsInfo(
          fileName = result.fileName,
          format = result.format
        )
      }
    }
  }

  sealed class Effect {
    data class PackageListLoadFailed(val initializing: Boolean) : Effect()
    data class ReloadApps(val obj: Any? = null) : Effect()
    data class UpdateInitProgress(val progress: Int) : Effect()
    data class UpdateAppListStatus(val status: Int) : Effect()
    data class PackageChanged(val packageChangeState: PackageChangeState) : Effect()
  }

  data class AppListAdvancedMenuState(
    val displayOptions: Int,
    val itemDisplayOptions: Int,
    val colorfulRuleIcon: Boolean
  )

  data class ToolbarSearchMenuState(
    val isExpanded: Boolean = false,
    val query: String = ""
  )

  data class AppListSearchQueryChange(
    val shouldRefreshItems: Boolean,
    val action: AppListSearchCommandAction
  )

  sealed interface AppListUpdate {
    data object OnlySelf : AppListUpdate
    data class Content(val plan: BuildAppListUpdatePlanUseCase.Plan) : AppListUpdate
  }

  sealed interface AppListSearchCommandAction {
    data object None : AppListSearchCommandAction
    data object EasterEgg : AppListSearchCommandAction
    data object DebugModeEnabled : AppListSearchCommandAction
    data object UserModeEnabled : AppListSearchCommandAction
    data class DumpAppsInfo(
      val fileName: String,
      val format: ExportAppListUseCase.Format
    ) : AppListSearchCommandAction
  }

  fun dumpAppsInfo(
    uri: Uri,
    format: ExportAppListUseCase.Format
  ) {
    viewModelScope.launch(Dispatchers.IO) {
      runCatching {
        exportAppListToUriUseCase(uri, format)
      }.onFailure {
        Timber.e(it)
      }
    }
  }

  fun clearMenuState() {
    toolbarSearchMenuState = ToolbarSearchMenuState()
  }
}

private const val MANUAL_REFRESH_LOADING_MIN_DURATION_MS = 450L
