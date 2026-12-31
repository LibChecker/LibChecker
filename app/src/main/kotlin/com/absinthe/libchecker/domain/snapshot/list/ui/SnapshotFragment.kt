package com.absinthe.libchecker.domain.snapshot.list.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.text.Html
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.content.ContextCompat
import androidx.core.view.marginBottom
import androidx.core.view.marginTop
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.databinding.FragmentSnapshotBinding
import com.absinthe.libchecker.domain.app.list.GetRandomAppIconUseCase
import com.absinthe.libchecker.domain.snapshot.backup.ui.SnapshotBackupBottomSheetDialogFragment
import com.absinthe.libchecker.domain.snapshot.comparison.ui.ComparisonActivity
import com.absinthe.libchecker.domain.snapshot.detail.ui.launchSnapshotDetail
import com.absinthe.libchecker.domain.snapshot.detail.ui.model.shouldShowSnapshotNoDiffPopup
import com.absinthe.libchecker.domain.snapshot.detail.ui.saveSnapshotDetail
import com.absinthe.libchecker.domain.snapshot.detail.ui.view.SnapshotEmptyView
import com.absinthe.libchecker.domain.snapshot.detail.ui.whileSnapshotNavigationResumed
import com.absinthe.libchecker.domain.snapshot.display.BuildSnapshotItemDisplayDataUseCase
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotCapturePlan
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotDashboardAction
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotDashboardDisplayData
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotSystemProp
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotSystemPropDisplayData
import com.absinthe.libchecker.domain.snapshot.list.model.buildSnapshotDashboardDescription
import com.absinthe.libchecker.domain.snapshot.list.model.buildSnapshotDashboardTimestampDescription
import com.absinthe.libchecker.domain.snapshot.list.model.buildSnapshotSystemPropDisplayData
import com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotListViewModel
import com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotUiState
import com.absinthe.libchecker.domain.snapshot.list.ui.adapter.SnapshotAdapter
import com.absinthe.libchecker.domain.snapshot.list.ui.view.SnapshotDashboardView
import com.absinthe.libchecker.domain.snapshot.timenode.ui.TimeNodeBottomSheetDialogFragment
import com.absinthe.libchecker.domain.snapshot.track.ui.TrackActivity
import com.absinthe.libchecker.services.ShootService
import com.absinthe.libchecker.ui.base.BaseActivity
import com.absinthe.libchecker.ui.base.BaseAlertDialogBuilder
import com.absinthe.libchecker.ui.base.BaseListControllerFragment
import com.absinthe.libchecker.ui.home.INavViewContainer
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.Telemetry
import com.absinthe.libchecker.utils.Toasty
import com.absinthe.libchecker.utils.extensions.copyToClipboard
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.fullWidthParams
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getDrawable
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.isRepeatedClick
import com.absinthe.libchecker.utils.extensions.setSpaceFooterView
import com.absinthe.libchecker.view.span.CenterAlignImageSpan
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.activityViewModel
import timber.log.Timber

const val VF_LOADING = 0
const val VF_LIST = 1
private val SNAPSHOT_SCHEME_TIP_PREFIX = Regex("""^.{1,12}?[：:]\s*""")

internal fun resolveSnapshotDisplayedChild(
  isListReady: Boolean,
  isComparingActive: Boolean
): Int {
  return if (isListReady && !isComparingActive) VF_LIST else VF_LOADING
}

class SnapshotFragment : BaseListControllerFragment<FragmentSnapshotBinding>() {

  override fun inflateBinding(inflater: LayoutInflater) = FragmentSnapshotBinding.inflate(inflater)

  private val viewModel: SnapshotListViewModel by activityViewModel()
  private val getRandomAppIcon: GetRandomAppIconUseCase by inject()
  private val buildSnapshotItemDisplayData: BuildSnapshotItemDisplayDataUseCase by inject()
  private var renderer: SnapshotListRenderer? = null

  private lateinit var requestPermissionLauncher: ActivityResultLauncher<String>
  private var saveItem: MenuItem? = null
  private var advancedItem: MenuItem? = null
  private val advancedMenuTag = SnapshotMenuBSDFragment::class.java.name

  override fun init() {
    val context = (this.context as? BaseActivity<*>) ?: return
    val dashboard =
      SnapshotDashboardView(ContextThemeWrapper(context, R.style.AlbumMaterialCard)).apply {
        layoutParams = fullWidthParams(ViewGroup::MarginLayoutParams).also {
          val horizontalMargin = resources.getDimensionPixelSize(R.dimen.main_list_horizontal_padding)
          it.setMargins(horizontalMargin, 2.dp, horizontalMargin, 2.dp)
        }
      }

    val adapter = SnapshotAdapter(buildSnapshotItemDisplayData)
    val scope = viewLifecycleOwner.lifecycleScope
    scope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        viewModel.trackRevisions.collect(viewModel::onTrackRevision)
      }
    }
    val manager = context.supportFragmentManager
    manager.setFragmentResultListener(TimeNodeBottomSheetDialogFragment.RESULT, viewLifecycleOwner) { _, result ->
      val timestamp = result.getLong(TimeNodeBottomSheetDialogFragment.TIMESTAMP)
      if (viewModel.selectedSnapshotTimestamp != timestamp) {
        viewModel.refreshSnapshotTimestamp(timestamp, shouldClearDiff = true)
      }
    }
    fun changeTimeNode(manage: Boolean = false) {
      val tag = TimeNodeBottomSheetDialogFragment::class.java.name
      if (manager.isStateSaved || manager.findFragmentByTag(tag) != null) return
      TimeNodeBottomSheetDialogFragment.newInstance(
        selectedTimestamp = if (manage) 0L else viewModel.selectedSnapshotTimestamp,
        manage = manage
      ).showNow(manager, tag)
    }
    fun handleDashboardAction(action: SnapshotDashboardAction) {
      when (action) {
        SnapshotDashboardAction.Comparison -> startActivity(Intent(context, ComparisonActivity::class.java))

        SnapshotDashboardAction.Track -> startActivity(Intent(context, TrackActivity::class.java))

        SnapshotDashboardAction.Management -> changeTimeNode(manage = true)

        SnapshotDashboardAction.BackupRestore -> {
          val manager = context.supportFragmentManager
          val tag = SnapshotBackupBottomSheetDialogFragment::class.java.name
          if (!manager.isStateSaved && manager.findFragmentByTag(tag) == null) {
            SnapshotBackupBottomSheetDialogFragment.newInstance().showNow(manager, tag)
          }
        }
      }
    }
    childFragmentManager.setFragmentResultListener(SnapshotActionsSheet.RESULT_KEY, viewLifecycleOwner) { _, result ->
      result.getString(SnapshotActionsSheet.ACTION)?.let { handleDashboardAction(SnapshotDashboardAction.valueOf(it)) }
    }
    fun renderDashboard(state: SnapshotUiState) {
      dashboard.bind(
        data = buildDashboardDisplayData(
          timestampText = if (state.timestamp == 0L) getString(R.string.snapshot_none) else viewModel.getFormatDateString(state.timestamp),
          appsCountText = state.count?.let { String.format(Locale.getDefault(), "%d / %d", it.snapshotCount, it.appCount) }.orEmpty(),
          systemProps = state.displaySystemProps(resources)
        ),
        onOpenActions = {
          val manager = childFragmentManager
          val tag = SnapshotActionsSheet::class.java.name
          if (!manager.isStateSaved && manager.findFragmentByTag(tag) == null) {
            SnapshotActionsSheet().showNow(manager, tag)
          }
        },
        onChangeTimestamp = { changeTimeNode() }
      )
    }

    val emptyView = SnapshotEmptyView(context).apply {
      layoutParams = fullWidthParams(FrameLayout::LayoutParams)
      if (viewModel.selectedSnapshotTimestamp == 0L) {
        text.text = getString(R.string.snapshot_no_snapshot)
      }
    }

    // The dashboard shares the RecyclerView with the empty state. Center the latter
    // in the remaining viewport instead of giving it another full screen of height.
    fun updateEmptyStateHeight() {
      val list = binding.list
      if (list.height == 0) return
      val availableHeight = (
        list.height - list.paddingTop - list.paddingBottom -
          dashboard.height - dashboard.marginTop - dashboard.marginBottom - 16.dp
        ).takeIf { it > 0 } ?: ViewGroup.LayoutParams.WRAP_CONTENT
      if (emptyView.layoutParams.height != availableHeight) {
        emptyView.layoutParams = emptyView.layoutParams.apply { height = availableHeight }
      }
      // BRVAH copies the state view size into its wrapper when creating the row.
      (emptyView.parent as? View)?.let { container ->
        if (container.layoutParams.height != availableHeight) {
          container.layoutParams = container.layoutParams.apply { height = availableHeight }
        }
      }
    }
    binding.list.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateEmptyStateHeight() }
    dashboard.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateEmptyStateHeight() }

    adapter.apply {
      dashboard.also {
        setHeaderView(it)
      }
      stateView = emptyView
      isUseStateViewSize = true
      isStateViewEnable = true
      setOnItemClickListener { _, view, position ->
        if (view.isRepeatedClick()) {
          return@setOnItemClickListener
        }

        val item = getItem(position)
        if (item.shouldShowSnapshotNoDiffPopup()) {
          viewLifecycleOwner.lifecycleScope.launch {
            runCatching {
              whileSnapshotNavigationResumed(viewLifecycleOwner.lifecycle) {
                val id = context.saveSnapshotDetail(item)
                SnapshotNoDiffBSDFragment.newInstance(id)
                  .show(context.supportFragmentManager, SnapshotNoDiffBSDFragment::class.java.name)
              }
            }.getOrElseRecoverable { e ->
              Timber.e(e, "Failed to open snapshot popup")
              Toasty.showLong(context, R.string.toast_cant_open_app)
            }
          }
        } else {
          viewLifecycleOwner.lifecycleScope.launch {
            context.launchSnapshotDetail(viewLifecycleOwner, item)
          }
        }
      }
    }

    val listRenderer = SnapshotListRenderer(adapter, scope, ::renderDashboard) { rows ->
      emptyView.text.setText(if (viewModel.uiState.value.timestamp == 0L) R.string.snapshot_no_snapshot else R.string.snapshot_empty_list_title)
      renderControls(viewModel.uiState.value)
      searchDelegate.onSearchResultsApplied(rows.renderState.highlightText, rows.items.isEmpty())
      scope.launch {
        delay(250)
        if (isResumed && !binding.list.canScrollVertically(-1)) {
          (activity as? INavViewContainer)?.showNavigationView()
        }
      }
    }
    renderer = listRenderer
    binding.apply {
      list.apply {
        this.adapter = adapter
        itemAnimator = listRenderer.animator
        wireListScreenChrome(this)
        layoutManager = createListScreenLayoutManager(resources.configuration)

        scrollToPosition(0)
      }
      vfContainer.apply {
        setInAnimation(activity, R.anim.anim_fade_in)
        setOutAnimation(activity, R.anim.anim_fade_out)
        setOnDisplayedChildChangedListener {
          adapter.setSpaceFooterView()
        }
      }
      loading.loadingView.setAppIconHighlightProvider { getRandomAppIcon() }
    }

    viewModel.uiState.onEach { state ->
      listRenderer.render(state)
      renderControls(state)
    }.launchIn(scope)
    scope.launch {
      viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        viewModel.effect.collect { failure ->
          when (failure) {
            SnapshotListViewModel.Failure.PackageList -> Toasty.showShort(context, R.string.package_list_load_failed)
            is SnapshotListViewModel.Failure.Capture -> Toasty.showShort(context, R.string.snapshot_history_update_failed)
          }
        }
      }
    }
  }

  override fun onAttach(context: Context) {
    super.onAttach(context)

    if (OsUtils.atLeastT()) {
      requestPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted: Boolean ->
          Timber.d("Request post notification: $isGranted")
        }
    }
  }

  override fun onResume() {
    super.onResume()
    renderer?.adapter?.setSpaceFooterView()
    renderControls(viewModel.uiState.value)
  }

  internal fun preview(timestamp: Long?) = viewModel.preview(timestamp)

  internal val displayedSnapshot
    get() = viewModel.uiState.value.takeIf { renderer?.hasCommitted(it) == true }

  override fun onPause() {
    viewModel.preview(null)
    super.onPause()
    (parentFragmentManager.findFragmentByTag(advancedMenuTag) as? SnapshotMenuBSDFragment)?.dismissAllowingStateLoss()
  }

  override fun onDestroyView() {
    binding.list.adapter = null
    binding.list.itemAnimator = null
    renderer = null
    isListReady = false
    saveItem = null
    advancedItem = null
    super.onDestroyView()
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    binding.list.layoutManager = createListScreenLayoutManager(newConfig)
  }

  override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
    menuInflater.inflate(R.menu.snapshot_menu, menu)
    saveItem = menu.findItem(R.id.save)
    advancedItem = menu.findItem(R.id.advanced)
    bindSearch(menu, viewModel.uiState.value.query)
    renderControls(viewModel.uiState.value)
  }

  override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
    val context = (this.context as? BaseActivity<*>) ?: return false
    if (menuItem.itemId == R.id.save) {
      if (!isListReady || viewModel.uiState.value.busy) {
        return false
      }
      val previous = viewModel.uiState.value.dropTarget
      fun computeNewSnapshot(dropPrevious: Boolean = false) {
        (context as INavViewContainer).showNavigationView()
        ShootService.request(context, previous.takeIf { dropPrevious })

        if (OsUtils.atLeastT()) {
          if (ContextCompat.checkSelfPermission(
              context,
              Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
          ) {
            if (!shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
              requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
          }
        }

        Telemetry.recordEvent(
          Constants.Event.SNAPSHOT_CLICK,
          mapOf("Action" to "Click to Save")
        )
      }

      when (val plan = viewModel.buildSnapshotCapturePlan()) {
        is SnapshotCapturePlan.Capture -> computeNewSnapshot(plan.dropPrevious)

        is SnapshotCapturePlan.ConfirmKeepPrevious -> {
          BaseAlertDialogBuilder(context)
            .setTitle(R.string.dialog_title_keep_previous_snapshot)
            .setMessage(buildSnapshotSchemeDialogContent(context, plan.bridgeUri))
            .setPositiveButton(R.string.btn_keep) { _, _ ->
              computeNewSnapshot(false)
            }
            .setNegativeButton(R.string.btn_drop) { _, _ ->
              computeNewSnapshot(true)
            }
            .setNeutralButton(android.R.string.cancel, null)
            .show()
            .findViewById<TextView>(android.R.id.message)
            ?.movementMethod = LinkMovementMethod.getInstance()
        }

        SnapshotCapturePlan.NoAction -> Unit
      }
    } else if (menuItem.itemId == R.id.advanced) {
      val manager = parentFragmentManager
      if (isListReady && !viewModel.uiState.value.busy && !manager.isStateSaved && manager.findFragmentByTag(advancedMenuTag) == null) {
        SnapshotMenuBSDFragment().show(manager, advancedMenuTag)
      }
    }
    return true
  }

  private fun buildSnapshotSchemeDialogContent(context: Context, scheme: String): CharSequence {
    val linkText = context.getString(R.string.url)
    val hintColor =
      context.getColorByAttr(com.google.android.material.R.attr.colorOnSurfaceVariant)
    val tip = Html.fromHtml(
      getString(R.string.snapshot_scheme_tip, linkText)
        .replace("<br>", " ")
        .replaceFirst(SNAPSHOT_SCHEME_TIP_PREFIX, ""),
      Html.FROM_HTML_MODE_COMPACT
    )
    return SpannableStringBuilder()
      .append(context.getString(R.string.dialog_message_keep_previous_snapshot))
      .append('\n')
      .apply {
        val iconStart = length
        append('\uFFFC')
        append('\u00A0')
        append(tip)
        android.R.drawable.ic_dialog_info.getDrawable(context)?.mutate()?.let { drawable ->
          val iconSize = 16.dp
          drawable.setTint(hintColor)
          drawable.setBounds(0, 0, iconSize, iconSize)
          setSpan(
            CenterAlignImageSpan(drawable),
            iconStart,
            iconStart + 1,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
          )
        }
        setSpan(
          RelativeSizeSpan(0.9f),
          iconStart,
          length,
          Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        setSpan(
          ForegroundColorSpan(hintColor),
          iconStart,
          length,
          Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )

        val start = indexOf(linkText)
        if (start >= 0) {
          setSpan(
            object : ClickableSpan() {
              override fun onClick(widget: View) {
                widget.context.copyToClipboard(scheme)
              }
            },
            start,
            start + linkText.length,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
          )
        }
      }
  }

  private fun renderControls(state: SnapshotUiState) {
    if (isDetached || !isBindingInitialized()) return
    isListReady = renderer?.hasCommitted(state) == true
    val child = resolveSnapshotDisplayedChild(isListReady, state.busy)
    val enabled = child == VF_LIST
    allowRefreshing = enabled
    saveItem?.isVisible = enabled
    advancedItem?.isVisible = enabled
    searchDelegate.setVisible(enabled)
    if (!enabled) binding.loading.setProgress(state.progress, state.progress > 1)
    if (binding.vfContainer.displayedChild == child) return
    if (enabled) binding.list.scrollToPosition(0)
    binding.vfContainer.displayedChild = child
  }

  override fun refreshAtTop() {
    viewModel.refreshSelectedSnapshot()
  }

  override fun onListQueryChanged(query: String) {
    viewModel.updateSnapshotSearchKeyword(query)
  }

  private fun buildDashboardDisplayData(
    timestampText: CharSequence,
    appsCountText: CharSequence,
    systemProps: List<SnapshotSystemPropDisplayData>
  ): SnapshotDashboardDisplayData {
    return SnapshotDashboardDisplayData(
      timestampText = timestampText,
      appsCountText = appsCountText,
      systemProps = systemProps,
      contentDescription = buildSnapshotDashboardDescription(
        timestampTitle = getString(R.string.snapshot_current_timestamp),
        timestampText = timestampText,
        appsCountTitle = getString(R.string.snapshot_apps_count),
        appsCountText = appsCountText
      ),
      timestampContentDescription = buildSnapshotDashboardTimestampDescription(
        actionTitle = getString(R.string.dialog_title_change_timestamp),
        timestampText = timestampText
      )
    )
  }
}

internal fun SnapshotUiState.displaySystemProps(resources: Resources) = systemProps.map { change ->
  val label = when (change.property) {
    SnapshotSystemProp.BUILD_ID -> R.string.snapshot_build_id
    SnapshotSystemProp.SECURITY_PATCH -> R.string.snapshot_build_security_patch
  }
  buildSnapshotSystemPropDisplayData(resources.getString(label), change.displayValue)
}
