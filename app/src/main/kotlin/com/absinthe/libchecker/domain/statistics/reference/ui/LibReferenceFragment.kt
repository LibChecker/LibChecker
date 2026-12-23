package com.absinthe.libchecker.domain.statistics.reference.ui

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.widget.FrameLayout
import androidx.core.view.doOnNextLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.databinding.FragmentLibReferenceBinding
import com.absinthe.libchecker.domain.app.list.ui.AdvancedMenuBSDFragment
import com.absinthe.libchecker.domain.home.recent.RecentVisit
import com.absinthe.libchecker.domain.statistics.chart.ui.ChartActivity
import com.absinthe.libchecker.domain.statistics.reference.TRACE_REFERENCE_RESULT_TO_FIRST_LAYOUT
import com.absinthe.libchecker.domain.statistics.reference.beginReferenceAsyncSection
import com.absinthe.libchecker.domain.statistics.reference.endReferenceAsyncSection
import com.absinthe.libchecker.domain.statistics.reference.model.LibReference
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceAction
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceListRenderState
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceLoadingState
import com.absinthe.libchecker.domain.statistics.reference.model.LibReferenceSearchLabels
import com.absinthe.libchecker.domain.statistics.reference.model.resolveReferenceIcon
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceUiState
import com.absinthe.libchecker.domain.statistics.reference.presentation.LibReferenceViewModel
import com.absinthe.libchecker.domain.statistics.reference.ui.adapter.LIB_REFERENCE_PROVIDER
import com.absinthe.libchecker.domain.statistics.reference.ui.adapter.LibReferenceAdapter
import com.absinthe.libchecker.domain.statistics.reference.ui.adapter.MULTIPLE_APPS_ICON_PROVIDER
import com.absinthe.libchecker.ui.base.BaseActivity
import com.absinthe.libchecker.ui.base.BaseListControllerFragment
import com.absinthe.libchecker.ui.base.ListScreenChrome
import com.absinthe.libchecker.ui.home.INavViewContainer
import com.absinthe.libchecker.ui.home.RecentVisitItem
import com.absinthe.libchecker.ui.home.StatisticsHost
import com.absinthe.libchecker.ui.home.installRecentVisitDrag
import com.absinthe.libchecker.ui.navigation.launchLibReferencePage
import com.absinthe.libchecker.ui.navigation.showLibraryDetail
import com.absinthe.libchecker.utils.Telemetry
import com.absinthe.libchecker.utils.extensions.setSpaceFooterView
import com.absinthe.libchecker.utils.showToast
import com.absinthe.libchecker.view.app.EmptyListView
import com.absinthe.libraries.utils.utils.AntiShakeUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.androidx.viewmodel.ext.android.viewModel

const val VF_LOADING = 0
const val VF_LIST = 1
private const val VF_TREEMAP = 2
private const val VF_FAILED = 3

class LibReferenceFragment : BaseListControllerFragment<FragmentLibReferenceBinding>() {

  override fun inflateBinding(inflater: LayoutInflater) = FragmentLibReferenceBinding.inflate(inflater)

  private val libReferenceViewModel: LibReferenceViewModel by viewModel()
  private var listRenderState = LibReferenceListRenderState()
  private val refAdapter by lazy {
    listRenderState = listRenderState.copy(
      colorfulRuleIcon = libReferenceViewModel.colorfulRuleIcon
    )
    LibReferenceAdapter { action ->
      when (action) {
        is LibReferenceAction.DetailIconClicked -> showLibReferenceDetail(action.reference)
      }
    }.apply {
      bind(listRenderState)
    }
  }
  private var isTreemap: Boolean
    get() = libReferenceViewModel.treemapEnabled
    set(value) {
      libReferenceViewModel.treemapEnabled = value
      (activity as? StatisticsHost)?.updateStatisticsIcon(value)
    }
  private var displayed: LibReferenceUiState.Rows? = null
  private var treemapDelegate: ReferenceTreemapDelegate? = null
  private var advancedMenuBSDFragment: LibReferenceMenuBSDFragment? = null
  private var hasReportedFirstListLayout = false
  private var resultToFirstLayoutTraceActive = false
  private var prewarmIndex = 0
  private val resultToFirstLayoutTraceCookie = System.identityHashCode(this)
  private val prewarmViewTypes = IntArray(8) { LIB_REFERENCE_PROVIDER } +
    IntArray(4) { MULTIPLE_APPS_ICON_PROVIDER }
  private val prewarmNextViewHolder = object : Runnable {
    override fun run() {
      if (!isBindingInitialized() || prewarmIndex >= prewarmViewTypes.size || binding.vfContainer.displayedChild != VF_LOADING) {
        return
      }
      val viewType = prewarmViewTypes[prewarmIndex++]
      runCatching {
        val holder = refAdapter.createViewHolder(binding.list, viewType)
        binding.list.recycledViewPool.putRecycledView(holder)
      }
      binding.list.postOnAnimation(this)
    }
  }

  override fun init() {
    val context = (context as? BaseActivity<*>) ?: return

    binding.apply {
      list.apply {
        adapter = refAdapter
        installRecentVisitDrag(this) { row, position, touch ->
          val item = refAdapter.data.getOrNull(position) ?: return@installRecentVisitDrag false
          val label = item.rule?.label?.takeIf(String::isNotBlank) ?: item.resolvedLabel ?: item.libName
          val iconRes = resolveReferenceIcon(item.libName, item.type, item.rule)
          val icon = context.getDrawable(iconRes) ?: return@installRecentVisitDrag false
          val visit = RecentVisit(item.libName, item.type, label, item.referredList.toList())
          (activity as? StatisticsHost)?.pinListItem(
            row,
            touch,
            RecentVisitItem(visit, label, icon, tintIcon = item.rule?.isSimpleColorIcon == true || iconRes == R.drawable.ic_question)
          ) == true
        }
        layoutManager = LinearLayoutManager(context)
        wireListScreenChrome(this)
        setRecycledViewPool(
          recycledViewPool.apply {
            setMaxRecycledViews(LIB_REFERENCE_PROVIDER, 8)
            setMaxRecycledViews(MULTIPLE_APPS_ICON_PROVIDER, 4)
          }
        )
        postOnAnimation(prewarmNextViewHolder)
        listScreen?.installFastScroll {}
      }
      vfContainer.apply {
        addView(
          EmptyListView(context).apply {
            text.setText(R.string.package_list_load_failed)
            isFocusable = true
            setOnClickListener { requestComputeRef(true) }
          }
        )
        setInAnimation(activity, R.anim.anim_fade_in)
        setOutAnimation(activity, R.anim.anim_fade_out)
        setOnDisplayedChildChangedListener {
          refAdapter.setSpaceFooterView()
        }
      }
      loadingView.loadingView.setRuleIconHighlightProvider()
      treemap.colorfulRuleIcon = libReferenceViewModel.colorfulRuleIcon
      treemap.onReferenceClick = ::openReferenceApps
      treemapDelegate = ReferenceTreemapDelegate(
        binding,
        requireActivity(),
        viewLifecycleOwner,
        active = { isBindingInitialized() && this === binding && isResumed && isTreemap },
        showHint = {
          if (!libReferenceViewModel.pinchHintShown && advancedMenuBSDFragment?.dialog?.isShowing != true && treemap.showPinchHint()) {
            libReferenceViewModel.pinchHintShown = true
          }
        }
      )
    }

    refAdapter.apply {
      animationEnable = true
      setOnItemClickListener { _, view, position ->
        if (AntiShakeUtils.isInvalidClick(view)) {
          return@setOnItemClickListener
        }
        openReferenceApps(refAdapter.data[position])
      }
      stateView =
        EmptyListView(context).apply {
          layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
          )
        }
      isStateViewEnable = true
    }

    libReferenceViewModel.apply {
      setSearchLabels(searchLabels())
      // StateFlow replays the latest publication when the page returns, coalescing hidden changes.
      viewLifecycleOwner.lifecycleScope.launch {
        viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
          applicationRevision.collect { refreshChangedApplications() }
        }
      }
      viewLifecycleOwner.lifecycleScope.launch {
        viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
          launch {
            var previous: LibReferenceUiState? = null
            uiState.collect { state ->
              render(state, previous)
              previous = state
            }
          }
          launch {
            showEasterEgg.collect {
              if (!isResumed) return@collect
              context.showToast("🥚")
              Telemetry.recordEvent(Constants.Event.EASTER_EGG, mapOf("EASTER_EGG" to "Lib Reference Search"))
            }
          }
        }
      }
      showSystemAppsChanges.onEach {
        applyReferenceWork(
          onShowSystemAppsChanged(isVisible = isResumed)
        )
      }.launchIn(viewLifecycleOwner.lifecycleScope)
      thresholdChanges.onEach {
        applyReferenceWork(
          requestMatchRules(isVisible = isResumed, needShowLoading = false)
        )
      }.launchIn(viewLifecycleOwner.lifecycleScope)
    }
  }

  private val memoryCallbacks = object : ComponentCallbacks2 {
    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    @Deprecated("Legacy memory notification")
    override fun onLowMemory() = libReferenceViewModel.releaseIndex()

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
      if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
        level in ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW..ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
      ) {
        libReferenceViewModel.releaseIndex()
      }
    }
  }

  override fun onAttach(context: Context) {
    super.onAttach(context)
    context.applicationContext.registerComponentCallbacks(memoryCallbacks)
  }

  override fun onDetach() {
    requireContext().applicationContext.unregisterComponentCallbacks(memoryCallbacks)
    super.onDetach()
  }

  internal val displayedCount get() = displayed?.takeIf { isListReady && it === libReferenceViewModel.uiState.value.rows }?.references?.size
  internal val loadFailed get() = libReferenceViewModel.uiState.value.loading == LibReferenceLoadingState.Failed

  internal fun previewOptions(options: Int) {
    applyReferenceWork(libReferenceViewModel.previewOptions(options))
  }

  override fun onPause() {
    libReferenceViewModel.previewOptions(null)
    super.onPause()
    advancedMenuBSDFragment?.dismiss()
    advancedMenuBSDFragment = null
    (activity as? INavViewContainer)?.hideProgressBar()
  }

  override fun onDestroyView() {
    treemapDelegate?.dispose()
    treemapDelegate = null
    displayed = null
    binding.list.adapter = null
    binding.list.removeCallbacks(prewarmNextViewHolder)
    finishFirstListLayoutTrace(reportFullyDrawn = false)
    super.onDestroyView()
  }

  override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
    menuInflater.inflate(R.menu.lib_ref_menu, menu)
    bindSearch(menu, libReferenceViewModel.searchQuery.value)
  }

  override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
    val context = (context as? BaseActivity<*>) ?: return false
    if (menuItem.itemId == R.id.filter) {
      advancedMenuBSDFragment?.dismiss()
      advancedMenuBSDFragment = LibReferenceMenuBSDFragment().apply {
        setDisplayModeListener(isTreemap) { enabled ->
          isTreemap = enabled
        }
        setOptionChangeListener(
          initialOptions = libReferenceViewModel.getLibReferenceOptions(),
          colorfulRuleIcon = libReferenceViewModel.colorfulRuleIcon,
          onOptionChanged = libReferenceViewModel::setLibReferenceOption
        )
        setOnDismissListener { optionsDiff ->
          if (optionsDiff > 0) {
            refreshList()
          }
          advancedMenuBSDFragment = null
        }
      }
      advancedMenuBSDFragment?.show(context.supportFragmentManager, AdvancedMenuBSDFragment::class.java.name)
    } else if (menuItem.itemId == R.id.chart) {
      startActivity(Intent(context, ChartActivity::class.java))
    }
    return true
  }

  private fun refreshList() {
    applyReferenceWork(libReferenceViewModel.requestMatchRules(isVisible = isResumed, needShowLoading = true))
    Telemetry.recordEvent(
      Constants.Event.LIB_REFERENCE_FILTER_TYPE,
      mapOf(
        Telemetry.Param.CONTENT_TYPE to
          libReferenceViewModel.getLibReferenceOptionsString()
      )
    )
  }

  private fun requestComputeRef(needShowLoading: Boolean) {
    applyReferenceWork(
      libReferenceViewModel.requestComputeReference(
        isVisible = isResumed,
        needShowLoading = needShowLoading
      )
    )
  }

  private fun applyReferenceWork(plan: LibReferenceViewModel.ReferenceWorkPlan?) {
    plan ?: return
    isListReady = false
    if (plan.shouldShowLoading) {
      flip(VF_LOADING)
    }
  }

  private fun showLibReferenceDetail(ref: LibReference) {
    val context = (context as? BaseActivity<*>) ?: return
    viewLifecycleOwner.lifecycleScope.launch {
      val request = libReferenceViewModel.buildDetailDialogRequest(ref.libName, ref.type) ?: return@launch
      context.findViewById<View>(androidx.appcompat.R.id.search_src_text)?.clearFocus()
      context.supportFragmentManager.showLibraryDetail(request.name, request.type, request.regexName)
    }
  }

  private fun searchLabels() = LibReferenceSearchLabels(
    notMarkedLabel = getString(R.string.not_marked_lib),
    permissionFallbackLabel = getString(R.string.ref_category_perm),
    metadataLabel = getString(R.string.ref_category_metadata),
    packageLabel = getString(R.string.ref_category_package)
  )

  override fun onListQueryChanged(query: String) {
    libReferenceViewModel.onSearchQueryChanged(query)
  }

  private fun render(state: LibReferenceUiState, previous: LibReferenceUiState?) {
    if (state.loading != null && previous?.loading != state.loading) {
      if (state.loading == LibReferenceLoadingState.Failed) flip(VF_FAILED) else binding.loadingView.bind(state.loading)
    }
    if (previous?.searching != state.searching && isResumed) {
      val host = activity as? INavViewContainer
      if (state.searching) host?.showProgressBar() else host?.hideProgressBar()
    }
    if (previous?.colorfulRuleIcon != state.colorfulRuleIcon) {
      binding.treemap.colorfulRuleIcon = state.colorfulRuleIcon
      if (updateListRenderState { it.copy(colorfulRuleIcon = state.colorfulRuleIcon) }) {
        refAdapter.notifyItemRangeChanged(0, refAdapter.itemCount)
      }
    }
    if (state.rows != null && previous?.rows !== state.rows) {
      submitRows(state.rows)
    } else if (previous != null && previous.treemap != state.treemap && isListReady) {
      flip(VF_LIST)
    }
  }

  private fun submitRows(state: LibReferenceUiState.Rows) {
    val owner = viewLifecycleOwner
    updateListRenderState { it.copy(highlightText = state.query) }
    beginFirstListLayoutTrace()
    refAdapter.submitList(state.references) {
      if (owner.lifecycle.currentState == Lifecycle.State.DESTROYED || libReferenceViewModel.uiState.value.rows !== state) return@submitList
      val animate = displayed?.let { it.query != state.query } == true
      displayed = state
      searchDelegate.onSearchResultsApplied(state.query, state.references.isEmpty())
      isListReady = true
      flip(VF_LIST, animate)
      scheduleFirstListPresentation()
      refAdapter.setSpaceFooterView()
    }
  }

  private fun updateListRenderState(
    transform: (LibReferenceListRenderState) -> LibReferenceListRenderState
  ): Boolean {
    val currentAdapter = refAdapter
    val state = transform(listRenderState)
    if (state == listRenderState) {
      return false
    }
    listRenderState = state
    currentAdapter.bind(state)
    return true
  }

  override val alternateScrollTarget: View? get() = if (isTreemap) binding.treemap else null

  override fun onResume() {
    super.onResume()
    if (isTreemap) (activity as? INavViewContainer)?.showNavigationView()
    refAdapter.setSpaceFooterView()
    applyReferenceWork(
      libReferenceViewModel.onReferencePageVisible(hasDisplayedReferences = refAdapter.data.isNotEmpty())
    )
  }

  private fun openReferenceApps(item: LibReference) {
    activity?.findViewById<View>(androidx.appcompat.R.id.search_src_text)?.clearFocus()
    activity?.launchLibReferencePage(
      item.libName,
      item.rule?.label,
      item.type,
      item.referredList.toTypedArray()
    )
  }

  private fun flip(child: Int, animate: Boolean = false) {
    val target = if (child == VF_LIST && isTreemap) VF_TREEMAP else child
    allowRefreshing = target == VF_LIST
    if (target == VF_TREEMAP) {
      displayed?.let { treemapDelegate?.render(it, animate) }
      listScreen?.cancelReturnTop()
      if (isResumed) {
        (activity as? INavViewContainer)?.showNavigationView()
        listScreen?.show(alternateScrollTarget)
      }
    } else if (target == VF_LIST && isResumed) {
      listScreen?.show(alternateScrollTarget)
    }
    searchDelegate.setVisible(child == VF_LIST)
    if (binding.vfContainer.displayedChild == target) return
    if (target == VF_LIST && binding.vfContainer.displayedChild == VF_LOADING) {
      binding.list.scrollToPosition(0)
    }
    binding.vfContainer.displayedChild = target
  }

  private fun beginFirstListLayoutTrace() {
    if (hasReportedFirstListLayout || resultToFirstLayoutTraceActive) {
      return
    }
    resultToFirstLayoutTraceActive = true
    beginReferenceAsyncSection(
      TRACE_REFERENCE_RESULT_TO_FIRST_LAYOUT,
      resultToFirstLayoutTraceCookie
    )
  }

  private fun scheduleFirstListPresentation() {
    val content = if (isTreemap) binding.treemapContainer else binding.list
    content.doOnNextLayout {
      content.postOnAnimation {
        finishFirstListLayoutTrace(reportFullyDrawn = true)
      }
    }
  }

  private fun finishFirstListLayoutTrace(reportFullyDrawn: Boolean) {
    if (!resultToFirstLayoutTraceActive) {
      return
    }
    resultToFirstLayoutTraceActive = false
    endReferenceAsyncSection(
      TRACE_REFERENCE_RESULT_TO_FIRST_LAYOUT,
      resultToFirstLayoutTraceCookie
    )
    if (reportFullyDrawn && !hasReportedFirstListLayout) {
      hasReportedFirstListLayout = true
      activity?.reportFullyDrawn()
    }
  }
}
