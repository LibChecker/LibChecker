package com.absinthe.libchecker.domain.app.list.ui

import android.content.Context
import android.content.res.Configuration
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.widget.FrameLayout
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.SearchView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.children
import androidx.core.view.doOnNextLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.STATUS_INIT_END
import com.absinthe.libchecker.annotation.STATUS_NOT_START
import com.absinthe.libchecker.annotation.STATUS_START_INIT
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.constant.GlobalValues
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.data.InstallMarkerStore
import com.absinthe.libchecker.data.InstallMarkerStore.Marker
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.databinding.FragmentAppListBinding
import com.absinthe.libchecker.domain.app.list.GetAppLightColorUseCase
import com.absinthe.libchecker.domain.app.list.GetRandomAppIconUseCase
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_APPLY_UPDATE_MAIN
import com.absinthe.libchecker.domain.app.list.TRACE_APP_LIST_REMAINING_ITEM_VIEW_STATES
import com.absinthe.libchecker.domain.app.list.model.AppListRenderState
import com.absinthe.libchecker.domain.app.list.traceAppListSection
import com.absinthe.libchecker.domain.app.list.traceAppListSuspendSection
import com.absinthe.libchecker.domain.app.list.ui.adapter.AppAdapter
import com.absinthe.libchecker.domain.app.list.ui.view.AppItemView
import com.absinthe.libchecker.domain.app.list.usecase.GetAppListPackageStatesUseCase
import com.absinthe.libchecker.domain.home.presentation.AppListSnapshots
import com.absinthe.libchecker.domain.home.presentation.HomeViewModel
import com.absinthe.libchecker.domain.home.recent.RecentVisit
import com.absinthe.libchecker.domain.home.ui.INavViewContainer
import com.absinthe.libchecker.domain.home.ui.MainActivity
import com.absinthe.libchecker.domain.home.ui.view.RecentVisitItem
import com.absinthe.libchecker.domain.home.ui.view.installRecentVisitDrag
import com.absinthe.libchecker.ui.animator.ParticleRemoveItemAnimator
import com.absinthe.libchecker.ui.animator.positionAtTop
import com.absinthe.libchecker.ui.base.BaseActivity
import com.absinthe.libchecker.ui.base.BaseListControllerFragment
import com.absinthe.libchecker.ui.base.ListScreenChrome
import com.absinthe.libchecker.ui.base.shouldHandleListSearchQueryChange
import com.absinthe.libchecker.utils.Telemetry
import com.absinthe.libchecker.utils.extensions.doOnMainThreadIdle
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.launchDetailPage
import com.absinthe.libchecker.utils.extensions.launchDocument
import com.absinthe.libchecker.utils.extensions.setSpaceFooterView
import com.absinthe.libchecker.utils.harmony.HarmonyOsUtil
import com.absinthe.libchecker.utils.showToast
import com.absinthe.libchecker.view.app.EmptyListView
import com.absinthe.libraries.utils.utils.AntiShakeUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.fastscroll.FastScrollerBuilder
import org.koin.android.ext.android.inject
import timber.log.Timber

const val VF_LOADING = 0
const val VF_LIST = 1
const val VF_INIT = 2
const val VF_REJECT = 3
private const val APP_LIST_UPDATE_DEBOUNCE_MS = 250L
private const val APP_LIST_FILTER_AND_SORT_OPTIONS =
  AdvancedOptions.SHOW_SYSTEM_APPS or
    AdvancedOptions.SHOW_SYSTEM_FRAMEWORK_APPS or
    AdvancedOptions.SHOW_OVERLAYS or
    AdvancedOptions.SHOW_64_BIT_APPS or
    AdvancedOptions.SHOW_32_BIT_APPS or
    AdvancedOptions.SORT_BY_NAME or
    AdvancedOptions.SORT_BY_UPDATE_TIME or
    AdvancedOptions.SORT_BY_TARGET_API

class AppListFragment :
  BaseListControllerFragment<FragmentAppListBinding>(),
  SearchView.OnQueryTextListener {

  override fun inflateBinding(inflater: LayoutInflater) = FragmentAppListBinding.inflate(inflater)

  private val installMarkers: InstallMarkerStore by inject()
  private val isFirstLaunch get() = !installMarkers.isMarked(Marker.APP_LIST_INITIALIZED)
  private val getRandomAppIcon: GetRandomAppIconUseCase by inject()
  private val getAppLightColor: GetAppLightColorUseCase by inject()
  private var displayedPackages: Set<String>? = null
  private var lightJob: Job? = null
  private val appAdapter = AppAdapter().apply { setHasStableIds(true) }
  private val particleItemAnimator = ParticleRemoveItemAnimator().apply {
    supportsChangeAnimations = false
  }
  private var appListRenderState = AppListRenderState()
  private var appliedRowState = AppListRenderState()
  private var appliedRevision: Long? = null
  private var pendingHighlightRefresh = false
  private var pendingReturnTop = false
  private var updateItemsJob: Job? = null
  private var itemViewStatesJob: Job? = null
  private var itemViewStatesGeneration = 0
  private var advancedMenuBSDFragment: AdvancedMenuBSDFragment? = null
  private var isFirstRequestChange = true
  private var isSearchTextClearOnce = false
  private var hasInitializedItems = false
  private var suppressImeOnNextSearchRestore = false
  private var pendingDumpAppsInfoAction: HomeViewModel.AppListSearchCommandAction.DumpAppsInfo? = null

  private var resetScrollbarNavigationReveal: (() -> Unit)? = null
  private lateinit var dumpAppsInfoResultLauncher: ActivityResultLauncher<String>
  private lateinit var queryAllPackagesPermissionLauncher: ActivityResultLauncher<String>

  override fun init() {
    val context = (context as? BaseActivity<*>) ?: return
    homeViewModel.onAppListViewCreated()
    appAdapter.also {
      it.setOnItemClickListener { _, view, position ->
        if (AntiShakeUtils.isInvalidClick(view)) {
          return@setOnItemClickListener
        }
        suppressImeOnNextSearchRestore = menu?.findItem(R.id.search)?.isActionViewExpanded == true
        activity?.launchDetailPage(homeViewModel.currentAppItem(it.getItem(position)))
      }
      it.stateView =
        EmptyListView(context).apply {
          layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
          )
        }
      it.isStateViewEnable = true
    }

    binding.apply {
      list.apply {
        adapter = appAdapter
        installRecentVisitDrag(this) { row, position, touch ->
          val rowItem = appAdapter.data.getOrNull(position) ?: return@installRecentVisitDrag false
          val item = homeViewModel.currentAppItem(rowItem)
          val icon = (row as? AppItemView)?.container?.icon?.drawable ?: return@installRecentVisitDrag false
          (activity as? MainActivity)?.pinListItem(row, touch, RecentVisitItem(RecentVisit(item.packageName), item.label, icon, item)) == true
        }
        itemAnimator = particleItemAnimator
        wireListScreenChrome(this)
        layoutManager = createListScreenLayoutManager(resources.configuration)
        setHasFixedSize(true)
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
          val firstRow = getChildAt(0) as? AppItemView ?: return@addOnLayoutChangeListener
          val rowType = getChildViewHolder(firstRow).itemViewType
          recycledViewPool.setMaxRecycledViews(rowType, childCount.coerceIn(5, 16))
        }
        addRecyclerListener { holder ->
          (holder.itemView as? AppItemView)?.container?.resetIconToPlaceholder()
        }
        viewLifecycleOwner.lifecycleScope.launch {
          viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            list.prefetchAdjacentAppIcons(appAdapter)
          }
        }
        FastScrollerBuilder(this).useMd2Style().build()
        resetScrollbarNavigationReveal =
          ListScreenChrome.installScrollbarNavigationReveal(
            recyclerView = this,
            coroutineScope = viewLifecycleOwner.lifecycleScope,
            isFragmentVisible = ::isFragmentVisible,
            isSearchTextClearOnce = { isSearchTextClearOnce },
            clearSearchTextFlag = { isSearchTextClearOnce = false },
            revealNavigation = { (activity as? INavViewContainer)?.showNavigationView() },
            onScrollbarScrolled = homeViewModel::onAppListUserScrolled
          )
        addOnScrollListener(object : RecyclerView.OnScrollListener() {
          override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
            if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
              homeViewModel.onAppListUserScrolled()
            }
          }
        })
      }
      vfContainer.apply {
        setInAnimation(activity, R.anim.anim_fade_in)
        setOutAnimation(activity, R.anim.anim_fade_out)
        setOnDisplayedChildChangedListener {
          appAdapter.setSpaceFooterView()
        }
      }
      rejectView.setOnClickListener {
        try {
          if (::queryAllPackagesPermissionLauncher.isInitialized && vfContainer.displayedChild == VF_REJECT) {
            queryAllPackagesPermissionLauncher.launch(Constants.GET_INSTALLED_APPS)
          }
        } catch (e: Exception) {
          Timber.e(e)
        }
      }
      initView.setProgress(0, false)
      initView.loadingView.setAppIconHighlightProvider { getRandomAppIcon() }
    }

    initObserver()
  }

  override fun onAttach(context: Context) {
    super.onAttach(context)
    dumpAppsInfoResultLauncher =
      registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) {
        val action = pendingDumpAppsInfoAction
        pendingDumpAppsInfoAction = null
        if (it != null && action != null) {
          homeViewModel.dumpAppsInfo(
            uri = it,
            format = action.format
          )
        }
      }
    queryAllPackagesPermissionLauncher =
      registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        if (homeViewModel.onPackagesPermissionResult(isGranted) && isAdded) {
          initApps()
        }
      }
  }

  override fun onResume() {
    super.onResume()
    if (homeViewModel.appListStatus == STATUS_START_INIT) {
      flip(VF_INIT)
      removeMenuProviderPreservingSearch()
    }
  }

  override fun onDestroyView() {
    appliedRevision = null
    pendingHighlightRefresh = false
    pendingReturnTop = false
    itemViewStatesGeneration++
    displayedPackages = null
    binding.list.adapter = null
    super.onDestroyView()
  }

  override fun onPause() {
    super.onPause()
    advancedMenuBSDFragment?.dismiss()
    advancedMenuBSDFragment = null
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    binding.list.layoutManager = createListScreenLayoutManager(newConfig)
  }

  override fun onQueryTextSubmit(query: String?): Boolean {
    return false
  }

  override fun onQueryTextChange(newText: String): Boolean {
    if (!shouldHandleListSearchQueryChange(viewLifecycleOwnerLiveData.value?.lifecycle?.currentState)) {
      return false
    }
    val shouldReturnTopAfterUpdate = shouldReturnAppListTopAfterSearch(
      previousQuery = appListRenderState.highlightText,
      newQuery = newText
    )
    val shouldSyncHighlight = appListRenderState.highlightText != newText
    val searchChange = homeViewModel.onAppListSearchQueryChanged(newText)
    if (searchChange.shouldRefreshItems || shouldSyncHighlight) {
      isSearchTextClearOnce = newText.isEmpty()
      bindAppListRenderState(appListRenderState.copy(highlightText = newText))
      updateItems(
        highlightRefresh = true,
        shouldReturnTopAfterUpdate = shouldReturnTopAfterUpdate
      )

      when (val action = searchChange.action) {
        HomeViewModel.AppListSearchCommandAction.None -> Unit

        HomeViewModel.AppListSearchCommandAction.EasterEgg -> {
          context?.showToast("🥚")
          Telemetry.recordEvent(
            Constants.Event.EASTER_EGG,
            mapOf("EASTER_EGG" to "AppList Search")
          )
        }

        HomeViewModel.AppListSearchCommandAction.DebugModeEnabled -> {
          context?.showToast("DEBUG MODE")
        }

        HomeViewModel.AppListSearchCommandAction.UserModeEnabled -> {
          context?.showToast("USER MODE")
        }

        is HomeViewModel.AppListSearchCommandAction.DumpAppsInfo -> {
          pendingDumpAppsInfoAction = action
          runCatching {
            if (!dumpAppsInfoResultLauncher.launchDocument(requireContext(), action.fileName)) {
              pendingDumpAppsInfoAction = null
            }
          }.onFailure {
            pendingDumpAppsInfoAction = null
            Timber.e(it)
            context?.showToast("Document API not working")
          }
        }
      }
    }
    return false
  }

  override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
    menuInflater.inflate(R.menu.app_list_menu, menu)
    this.menu = menu

    val context = context ?: return
    ListScreenChrome.installSearchMenuItem(
      menuItem = menu.findItem(R.id.search),
      context = context,
      queryHint = getText(R.string.search_hint),
      retainedQuery = homeViewModel.getAppListSearchQuery(),
      toolbarState = homeViewModel.getToolbarSearchMenuState(),
      listener = this,
      isListReady = isListReady,
      onExpanded = { searchView ->
        if (shouldSuppressImeAfterSearchRestore(suppressImeOnNextSearchRestore, true)) {
          suppressImeAfterSearchRestore(searchView)
        }
      }
    )
    suppressImeOnNextSearchRestore = false
  }

  private fun suppressImeAfterSearchRestore(searchView: SearchView) {
    searchView.clearFocus()
    searchView.post {
      if (!isAdded) {
        return@post
      }
      searchView.clearFocus()
      val activityWindow = requireActivity().window
      WindowInsetsControllerCompat(activityWindow, activityWindow.decorView)
        .hide(WindowInsetsCompat.Type.ime())
    }
  }

  override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
    when (menuItem.itemId) {
      R.id.advanced -> {
        activity?.let {
          advancedMenuBSDFragment?.dismiss()
          advancedMenuBSDFragment = AdvancedMenuBSDFragment().apply {
            val menuState = homeViewModel.getAppListAdvancedMenuState()
            setOptionChangeListener(
              displayOptions = menuState.displayOptions,
              onDisplayOptionsChanged = homeViewModel::setAppListDisplayOptions
            )
            setOnDismissListener { advancedDiff ->
              homeViewModel.onAppListAdvancedMenuDismissed(advancedDiff)
              advancedMenuBSDFragment = null
            }
          }.also { bsd ->
            bsd.show(
              it.supportFragmentManager,
              AdvancedMenuBSDFragment::class.java.name
            )
          }
        }
      }
    }
    return true
  }

  override fun onVisibilityChanged(visible: Boolean) {
    super.onVisibilityChanged(visible)
    onListScreenVisibilityChanged(visible, binding.list)
    if (visible) {
      appAdapter.setSpaceFooterView()
    } else {
      clearListLight()
      resetScrollbarNavigationReveal?.invoke()
    }
  }

  override fun getSuitableLayoutManager() = binding.list.layoutManager

  override fun onReturnTop() {
    if (!animateReturnTop(binding.list)) {
      if (!isListReady || appAdapter.data.isEmpty()) {
        flip(VF_LOADING)
      }
      if (isFirstLaunch) {
        initApps()
      } else {
        homeViewModel.requestChange(showLoadingFeedback = true)
      }
    }
  }

  private fun initObserver() {
    val viewScope = viewLifecycleOwner.lifecycleScope
    homeViewModel.apply {
      effect.onEach {
        when (it) {
          is HomeViewModel.Effect.PackageListLoadFailed -> {
            flip(VF_LIST)
            if (it.initializing) {
              restoreListMenu()
              updateItems()
            }
            context?.showToast(R.string.package_list_load_failed)
          }

          is HomeViewModel.Effect.ReloadApps -> {
            installMarkers.clear(Marker.APP_LIST_INITIALIZED)
            doOnMainThreadIdle {
              viewScope.launch { initApps() }
            }
          }

          is HomeViewModel.Effect.UpdateInitProgress -> {
            binding.initView.setProgress(it.progress, true)
          }

          is HomeViewModel.Effect.PackageChanged -> Unit

          is HomeViewModel.Effect.UpdateAppListStatus -> {
            Timber.d("AppList status updates to ${it.status}")
            when (it.status) {
              STATUS_START_INIT -> {
                isListReady = false
                flip(VF_INIT)
              }

              STATUS_INIT_END -> restoreListMenu()

              STATUS_NOT_START -> {
                if (HarmonyOsUtil.isHarmonyOs() && !installMarkers.isMarked(Marker.HARMONY_INITIALIZED)) {
                  initApps()
                  installMarkers.mark(Marker.HARMONY_INITIALIZED)
                }
              }
            }
          }
        }
      }.launchIn(viewScope)
      displayItemsFlow.onEach { latest ->
        if (latest.items.isEmpty() || (isFirstLaunch && !hasInitializedItems && !appListInitialized)) {
          initApps()
        } else {
          updateItems()
          if (isFirstRequestChange) {
            isFirstRequestChange = false
            homeViewModel.requestChange()
          }
        }
      }.launchIn(viewScope)
    }

    homeViewModel.appListDisplayOptionsChanges.onEach { diff ->
      updateItems(shouldReturnTopAfterUpdate = shouldReturnAppListTopAfterAdvancedMenuChange(diff))
    }.launchIn(viewScope)
  }

  private fun restoreListMenu() {
    removeMenuProviderPreservingSearch()
    activity?.addMenuProvider(this, viewLifecycleOwner, Lifecycle.State.RESUMED)
  }

  private fun removeMenuProviderPreservingSearch() {
    (menu?.findItem(R.id.search)?.actionView as? SearchView)?.setOnQueryTextListener(null)
    activity?.removeMenuProvider(this)
  }

  private fun updateItems(
    highlightRefresh: Boolean = false,
    shouldReturnTopAfterUpdate: Boolean = false
  ) {
    pendingHighlightRefresh = pendingHighlightRefresh || highlightRefresh
    pendingReturnTop = pendingReturnTop || shouldReturnTopAfterUpdate
    if (homeViewModel.appListStatus == STATUS_START_INIT) return
    val latest = homeViewModel.latestSnapshot ?: return
    if (latest.items.isEmpty()) return
    val generation = ++itemViewStatesGeneration
    itemViewStatesJob?.cancel()
    updateItemsJob?.cancel()
    updateItemsJob = updateItemsImpl(
      latest = latest,
      debounceSearch = highlightRefresh,
      highlightRefresh = pendingHighlightRefresh,
      generation = generation
    )
  }

  private fun updateItemsImpl(
    latest: AppListSnapshots.Snapshot,
    debounceSearch: Boolean,
    highlightRefresh: Boolean,
    generation: Int
  ) = viewLifecycleOwner.lifecycleScope.launch {
    if (debounceSearch) delay(APP_LIST_UPDATE_DEBOUNCE_MS)
    Timber.d("updateItemsImpl")
    val currentItems = appAdapter.data.toList()
    // A newer diff can supersede a submitted state before its rows were rebound.
    val previousState = appliedRowState
    val previousPackages = displayedPackages ?: currentItems.mapTo(mutableSetOf()) { it.packageName }
    val syncChanged = appliedRevision != null && appliedRevision != latest.revision
    val update = withContext(Dispatchers.IO) {
      homeViewModel.buildAppListUpdate(
        items = latest.items,
        syncChanged = syncChanged,
        isCurrentProcess64Bit = android.os.Process.is64Bit(),
        currentItems = currentItems,
        highlightRefresh = highlightRefresh
      )
    }
    val updatePlan = when (update) {
      HomeViewModel.AppListUpdate.OnlySelf -> {
        Timber.d("updateItemsImpl: only the app itself")
        if (homeViewModel.appListStatus != STATUS_START_INIT) {
          installMarkers.clear(Marker.APP_LIST_INITIALIZED)
          flip(VF_REJECT)
        }
        return@launch
      }

      is HomeViewModel.AppListUpdate.Content -> update.plan
    }

    val initial = updatePlan.content.renderState
    val initialItemViewStateCount = initial.itemViewStates.size
    val items = updatePlan.content.items
    val (renderState, changedRows) = withContext(Dispatchers.Default) {
      val pending = items.asSequence().drop(initialItemViewStateCount).map { it.packageName }
      initial.retainPendingRows(previousState, pending) to previousState.changedRows(
        items,
        0 until initialItemViewStateCount,
        initial.itemViewStates,
        previousPackages
      )
    }
    if (generation != itemViewStatesGeneration) return@launch
    if (isFirstLaunch && homeViewModel.appListInitialized) {
      installMarkers.mark(Marker.APP_LIST_INITIALIZED)
    }
    traceAppListSection(TRACE_APP_LIST_APPLY_UPDATE_MAIN) {
      appAdapter.apply {
        val packages = updatePlan.content.backingPackageNames
        val previous = displayedPackages
        val first = updatePlan.content.items.firstOrNull()?.packageName
        val light = if (previous != null && isResumed && GlobalValues.isBlurDesign) {
          pendingListLight(first?.takeUnless { it in previous }, updatePlan.removedPositions)
        } else {
          null
        }
        particleItemAnimator.prepareParticleRemovals(updatePlan.particleRemovalItemIds)
        bindAppListRenderState(renderState)

        setDiffNewData(updatePlan.content.items.toMutableList()) {
          if (generation != itemViewStatesGeneration || isDetached || !isBindingInitialized()) {
            return@setDiffNewData
          }
          appliedRevision = latest.revision
          displayedPackages = packages
          flip(VF_LIST)
          isListReady = true
          onSearchResultsApplied(updatePlan.content.renderState.highlightText, updatePlan.content.items.isEmpty())
          fun finishUpdate() {
            if (generation != itemViewStatesGeneration) return
            changedRows.forEach { notifyItemChanged(it) }
            if (highlightRefresh) notifyHighlightTextChanged()
            pendingHighlightRefresh = false
            appliedRowState = renderState
            updateRemainingItemViewStates(
              items = updatePlan.content.items,
              initialItemViewStateCount = initialItemViewStateCount,
              packageStateSnapshot = updatePlan.content.packageStateSnapshot,
              updateGeneration = generation
            )
          }
          if (binding.list.hasPendingAdapterUpdates()) {
            binding.list.doOnNextLayout { finishUpdate() }
          } else {
            finishUpdate()
          }

          setSpaceFooterView()
          val returningToTop = pendingReturnTop || updatePlan.shouldReturnTopAfterRequestChange
          pendingReturnTop = false
          if (returningToTop) {
            returnTopOfList()
          }
          if (light != null && (!returningToTop || light == AppListLight.Removal.BOTTOM)) {
            showListLight(light)
          }
        }
      }
    }
  }

  private fun pendingListLight(addedFirst: String?, removedPositions: List<Int>): AppListLight? {
    val list = binding.list
    if (!list.isShown || (addedFirst == null && removedPositions.isEmpty())) return null
    // Read the old layout before the diff shifts adapter positions. Rows behind the
    // translucent app bar are outside the readable viewport.
    val bottom = (activity as? MainActivity)?.appListVisibleBottom(list) ?: list.height
    val visible = list.children
      .filter { it.bottom > list.paddingTop && it.top < bottom }
      .map { list.getChildAdapterPosition(it) }
      .filter { it in appAdapter.data.indices }
      .toList()
    if (visible.isEmpty()) return null
    return appListLight(addedFirst, list.canScrollVertically(-1), removedPositions, visible.min()..visible.max())
  }

  private fun showListLight(light: AppListLight) {
    if (!isResumed || !isFragmentVisible()) return
    val host = activity as? MainActivity ?: return
    lightJob?.cancel()
    lightJob = viewLifecycleOwner.lifecycleScope.launch {
      val color = when (light) {
        is AppListLight.Install -> {
          val accent = getAppLightColor(light.packageName)
          if (!binding.list.canScrollVertically(-1) || appAdapter.data.firstOrNull()?.packageName != light.packageName) {
            return@launch
          }
          accent ?: host.getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
        }

        is AppListLight.Removal -> 0xFFFF555E.toInt()
      }
      if (GlobalValues.isBlurDesign && isResumed && isFragmentVisible()) {
        host.showAppListLight(color, light == AppListLight.Removal.BOTTOM)
      }
    }
  }

  private fun clearListLight() {
    lightJob?.cancel()
    lightJob = null
    (activity as? MainActivity)?.clearAppListLight()
  }

  private fun updateRemainingItemViewStates(
    items: List<LCItem>,
    initialItemViewStateCount: Int,
    packageStateSnapshot: GetAppListPackageStatesUseCase.PackageStateSnapshot,
    updateGeneration: Int
  ) {
    if (updateGeneration != itemViewStatesGeneration) {
      return
    }
    itemViewStatesGeneration++
    itemViewStatesJob?.cancel()
    if (items.isEmpty() || initialItemViewStateCount >= items.size) {
      return
    }

    val generation = itemViewStatesGeneration
    val previous = appListRenderState
    val remainingItems = items.subList(initialItemViewStateCount, items.size)
    itemViewStatesJob = viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
      val itemViewStates = traceAppListSuspendSection(TRACE_APP_LIST_REMAINING_ITEM_VIEW_STATES) {
        homeViewModel.buildAppListItemViewStates(remainingItems, packageStateSnapshot)
      }
      if (!isActive) {
        return@launch
      }
      val changedRows = previous.changedRows(items, initialItemViewStateCount until items.size, itemViewStates)
      val merged = previous.mergeItemViewStates(itemViewStates)
      withContext(Dispatchers.Main) {
        if (
          generation != itemViewStatesGeneration ||
          isDetached ||
          !isBindingInitialized() ||
          !hasSameAppList(items)
        ) {
          return@withContext
        }
        bindAppListRenderState(merged)
        changedRows.forEach { appAdapter.notifyItemChanged(it) }
        appliedRowState = merged
      }
    }
  }

  private fun hasSameAppList(items: List<LCItem>): Boolean {
    return appAdapter.data.size == items.size &&
      items.indices.all { index -> appAdapter.data[index].packageName == items[index].packageName }
  }

  private fun bindAppListRenderState(state: AppListRenderState) {
    appListRenderState = state
    appAdapter.bind(state)
  }

  private fun returnTopOfList() {
    cancelReturnTopAnimation()
    binding.list.apply {
      post {
        positionAtTop()
      }
    }
  }

  private fun flip(page: Int) = viewLifecycleOwnerLiveData.value?.lifecycleScope?.launch(Dispatchers.Main) {
    allowRefreshing = page == VF_LIST
    homeViewModel.setPackagesPermissionCheckPending(page == VF_REJECT)
    if (page == VF_LOADING && binding.loadingViewStub.parent != null) {
      binding.loadingViewStub.inflate()
    }
    if (binding.vfContainer.displayedChild != page) {
      Timber.d("flip to $page")
      binding.vfContainer.displayedChild = page
    }
    if (page == VF_INIT) {
      menu?.findItem(R.id.search)?.isVisible = false
    } else {
      menu?.findItem(R.id.search)?.isVisible = true
    }
  }

  private fun initApps() {
    itemViewStatesGeneration++
    updateItemsJob?.cancel()
    hasInitializedItems = true
    flip(VF_INIT)
    activity?.let {
      removeMenuProviderPreservingSearch()
      homeViewModel.initItems()
    }
  }
}

internal fun shouldSuppressImeAfterSearchRestore(
  suppressImeOnNextSearchRestore: Boolean,
  shouldExpand: Boolean
): Boolean {
  return suppressImeOnNextSearchRestore && shouldExpand
}

internal fun shouldReturnAppListTopAfterSearch(
  previousQuery: String,
  newQuery: String
): Boolean {
  return previousQuery != newQuery
}

internal fun shouldReturnAppListTopAfterAdvancedMenuChange(displayOptionsDiff: Int): Boolean {
  return displayOptionsDiff and APP_LIST_FILTER_AND_SORT_OPTIONS != 0
}

internal sealed interface AppListLight {
  data class Install(val packageName: String) : AppListLight
  enum class Removal : AppListLight { TOP, BOTTOM }
}

internal fun appListLight(
  addedFirst: String?,
  scrolled: Boolean,
  removedPositions: List<Int>,
  visible: IntRange
): AppListLight? = when {
  addedFirst != null && scrolled -> AppListLight.Install(addedFirst)
  removedPositions.any { it < visible.first } -> AppListLight.Removal.TOP
  removedPositions.any { it > visible.last } -> AppListLight.Removal.BOTTOM
  else -> null
}
