package com.absinthe.libchecker.domain.snapshot.list.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.text.Html
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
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
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.databinding.FragmentSnapshotBinding
import com.absinthe.libchecker.domain.app.list.GetRandomAppIconUseCase
import com.absinthe.libchecker.domain.app.sync.AppListSyncCoordinator
import com.absinthe.libchecker.domain.home.ui.INavViewContainer
import com.absinthe.libchecker.domain.snapshot.backup.ui.SnapshotBackupBottomSheetDialogFragment
import com.absinthe.libchecker.domain.snapshot.comparison.ui.ComparisonActivity
import com.absinthe.libchecker.domain.snapshot.detail.repository.SnapshotDetailPayloadRepository
import com.absinthe.libchecker.domain.snapshot.detail.ui.launchSnapshotDetail
import com.absinthe.libchecker.domain.snapshot.detail.ui.model.shouldShowSnapshotNoDiffPopup
import com.absinthe.libchecker.domain.snapshot.detail.ui.view.SnapshotEmptyView
import com.absinthe.libchecker.domain.snapshot.detail.ui.whileSnapshotNavigationResumed
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotCapturePlan
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotDashboardAction
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotDashboardDisplayData
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotSystemPropDisplayData
import com.absinthe.libchecker.domain.snapshot.list.model.buildSnapshotDashboardDescription
import com.absinthe.libchecker.domain.snapshot.list.model.buildSnapshotDashboardTimestampDescription
import com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotUiState
import com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotViewModel
import com.absinthe.libchecker.domain.snapshot.list.ui.adapter.SnapshotAdapter
import com.absinthe.libchecker.domain.snapshot.list.ui.view.SnapshotDashboardView
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotItemDisplayDataUseCase
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.timenode.ui.TimeNodeBottomSheetDialogFragment
import com.absinthe.libchecker.domain.snapshot.track.ui.TrackActivity
import com.absinthe.libchecker.services.OnShootListener
import com.absinthe.libchecker.services.ShootService
import com.absinthe.libchecker.ui.base.BaseActivity
import com.absinthe.libchecker.ui.base.BaseAlertDialogBuilder
import com.absinthe.libchecker.ui.base.BaseListControllerFragment
import com.absinthe.libchecker.ui.base.ListScreenChrome
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.Telemetry
import com.absinthe.libchecker.utils.Toasty
import com.absinthe.libchecker.utils.extensions.copyToClipboard
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getDrawable
import com.absinthe.libchecker.utils.extensions.setSpaceFooterView
import com.absinthe.libchecker.view.span.CenterAlignImageSpan
import com.absinthe.libraries.utils.utils.AntiShakeUtils
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

  private val appSync: AppListSyncCoordinator by activityViewModel()
  private val viewModel: SnapshotViewModel by activityViewModel()
  private val getRandomAppIcon: GetRandomAppIconUseCase by inject()
  private val payloadRepository: SnapshotDetailPayloadRepository by inject()
  private val buildSnapshotItemDisplayData: BuildSnapshotItemDisplayDataUseCase by inject()
  private var renderer: SnapshotListRenderer? = null

  private val shootListener = object : OnShootListener.Stub() {
    override fun onShootFailed() {
      lifecycleScope.launch(Dispatchers.Main) {
        viewModel.onSnapshotCaptureFailed()
      }
    }

    override fun onShootFinished(timestamp: Long) {
      lifecycleScope.launch(Dispatchers.Main) {
        viewModel.onSnapshotCaptureFinished(timestamp)
      }
    }

    override fun onProgressUpdated(progress: Int) {
      lifecycleScope.launch(Dispatchers.Main) {
        if (!isBindingInitialized()) return@launch
        flip(VF_LOADING)
        binding.loading.setProgress(progress, true)
      }
    }
  }
  private val shootServiceController by lazy(LazyThreadSafetyMode.NONE) {
    SnapshotShootServiceController(shootListener)
  }
  private lateinit var requestPermissionLauncher: ActivityResultLauncher<String>
  private var saveItem: MenuItem? = null
  private var advancedMenuBSDFragment: SnapshotMenuBSDFragment? = null

  override fun init() {
    val context = (this.context as? BaseActivity<*>) ?: return
    viewModel.onSnapshotServiceStateObserved(ShootService.isComputing)

    val dashboard =
      SnapshotDashboardView(ContextThemeWrapper(context, R.style.AlbumMaterialCard)).apply {
        layoutParams = ViewGroup.MarginLayoutParams(
          ViewGroup.LayoutParams.MATCH_PARENT,
          ViewGroup.LayoutParams.WRAP_CONTENT
        ).also {
          val horizontalMargin = resources.getDimensionPixelSize(R.dimen.main_list_horizontal_padding)
          it.setMargins(horizontalMargin, 2.dp, horizontalMargin, 2.dp)
        }
      }

    val adapter = SnapshotAdapter(buildSnapshotItemDisplayData)
    val scope = viewLifecycleOwner.lifecycleScope
    fun changeTimeNode(manage: Boolean = false) {
      viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
        val timeStampList = viewModel.getTimeStamps()
        withContext(Dispatchers.Main) {
          val manager = context.supportFragmentManager
          val tag = TimeNodeBottomSheetDialogFragment::class.java.name
          if (manager.isStateSaved || manager.findFragmentByTag(tag) != null) return@withContext
          TimeNodeBottomSheetDialogFragment.newInstance(
            ArrayList(timeStampList),
            if (manage) 0L else viewModel.selectedSnapshotTimestamp,
            manage = manage
          ).apply {
            if (manage) return@apply
            setOnItemClickListener { _, item ->
              if (viewModel.selectedSnapshotTimestamp != item.timestamp) {
                flip(VF_LOADING)
                viewModel.refreshSnapshotTimestamp(item.timestamp, shouldClearDiff = true)
              }
            }
            setOnDismissListener {
              if (viewModel.currentTimeStamp != viewModel.selectedSnapshotTimestamp) {
                flip(VF_LOADING)
                viewModel.refreshSelectedSnapshot(shouldClearDiff = true)
              }
            }
          }.showNow(manager, tag)
        }
      }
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
    renderDashboard(viewModel.uiState.value)

    val emptyView = SnapshotEmptyView(context).apply {
      layoutParams = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.WRAP_CONTENT
      )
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
        if (AntiShakeUtils.isInvalidClick(view)) {
          return@setOnItemClickListener
        }

        val item = getItem(position)
        if (item.shouldShowSnapshotNoDiffPopup()) {
          viewLifecycleOwner.lifecycleScope.launch {
            try {
              whileSnapshotNavigationResumed(viewLifecycleOwner.lifecycle) {
                val id = payloadRepository.save(item)
                SnapshotNoDiffBSDFragment.newInstance(id)
                  .show(context.supportFragmentManager, SnapshotNoDiffBSDFragment::class.java.name)
              }
            } catch (e: CancellationException) {
              throw e
            } catch (e: Exception) {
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
      isListReady = true
      if (viewModel.shouldAutoCompareSnapshot()) flip(VF_LIST)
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

    viewModel.apply {
      allSnapshots.onEach {
        if (viewModel.shouldAutoCompareSnapshot()) {
          flip(VF_LOADING)
          viewModel.refreshSelectedSnapshot()
        }
      }.launchIn(scope)
      uiState.onEach { state ->
        if (state.comparing) flip(VF_LOADING)
        listRenderer.render(state)
      }.launchIn(scope)
      comparingProgress.onEach {
        binding.loading.setProgress(it, it != 1)
      }.launchIn(scope)
    }
    appSync.packageChanges.onEach { change ->
      if (viewModel.shouldAutoCompareSnapshot()) viewModel.handlePackageChanged(change)
    }.launchIn(viewLifecycleOwner.lifecycleScope)
    viewModel.effect.onEach {
      flip(VF_LIST)
      Toasty.showShort(context, R.string.package_list_load_failed)
    }.launchIn(scope)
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
    val context = context ?: return

    if (!shootServiceController.isStarted) {
      shootServiceController.startAndBind(context)
    }

    if (viewModel.consumeTrackItemsChanged()) {
      flip(VF_LOADING)
      viewModel.compareDiff(viewModel.selectedSnapshotTimestamp)
    }

    if (viewModel.currentTimeStamp != viewModel.selectedSnapshotTimestamp) {
      flip(VF_LOADING)
      viewModel.refreshSelectedSnapshot(shouldClearDiff = true)
    }

    if (viewModel.shouldAutoCompareSnapshot()) {
      flip(
        resolveSnapshotDisplayedChild(
          isListReady = isListReady,
          isComparingActive = viewModel.isComparingActive()
        )
      )
    }
  }

  override fun onPause() {
    super.onPause()
    advancedMenuBSDFragment?.dismiss()
    advancedMenuBSDFragment = null
  }

  override fun onDestroyView() {
    binding.list.adapter = null
    binding.list.itemAnimator = null
    renderer = null
    isListReady = false
    saveItem = null
    super.onDestroyView()
    context?.applicationContext?.let {
      shootServiceController.release(it)
    }
  }

  override fun onConfigurationChanged(newConfig: Configuration) {
    super.onConfigurationChanged(newConfig)
    binding.list.layoutManager = createListScreenLayoutManager(newConfig)
  }

  override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
    menuInflater.inflate(R.menu.snapshot_menu, menu)
    saveItem = menu.findItem(R.id.save).apply { isVisible = binding.vfContainer.displayedChild == VF_LIST }
    bindSearch(menu, viewModel.searchQuery.value)
  }

  override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
    val context = (this.context as? BaseActivity<*>) ?: return false
    if (menuItem.itemId == R.id.save) {
      if (viewModel.isComparingActive() || shootServiceController.isShooting) {
        return false
      }
      fun computeNewSnapshot(dropPrevious: Boolean = false) {
        flip(VF_LOADING)
        (context as INavViewContainer).showNavigationView()
        shootServiceController.start(context)
        if (!shootServiceController.computeSnapshot(dropPrevious)) {
          Toasty.showShort(context, "Snapshot service error")
        }
        viewModel.onSnapshotCaptureStarted()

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
      activity?.let {
        advancedMenuBSDFragment?.dismiss()
        advancedMenuBSDFragment = SnapshotMenuBSDFragment().apply {
          setOnDismissListener { optionsDiff ->
            if (optionsDiff > 0) {
              viewModel.refreshRows()
            }
            advancedMenuBSDFragment = null
          }
        }
        advancedMenuBSDFragment?.show(
          it.supportFragmentManager,
          SnapshotMenuBSDFragment::class.java.name
        )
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

  private fun flip(child: Int) {
    if (isDetached || !isBindingInitialized()) {
      return
    }
    allowRefreshing = child == VF_LIST
    if (binding.vfContainer.displayedChild == child) {
      return
    }
    if (child == VF_LOADING) {
      saveItem?.isVisible = false
      searchDelegate.setVisible(false)
    } else {
      binding.list.scrollToPosition(0)
      saveItem?.isVisible = true
      searchDelegate.setVisible(true)
    }

    binding.vfContainer.displayedChild = child
  }

  override fun refreshAtTop() {
    flip(VF_LOADING)
    viewModel.compareDiff(viewModel.selectedSnapshotTimestamp)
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
