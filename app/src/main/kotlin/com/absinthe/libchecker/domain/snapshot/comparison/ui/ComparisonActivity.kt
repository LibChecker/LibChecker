package com.absinthe.libchecker.domain.snapshot.comparison.ui

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.createBitmap
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.GlobalValues
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.databinding.ActivityComparisonBinding
import com.absinthe.libchecker.domain.app.list.GetRandomAppIconUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.model.ComparisonDashboardAction
import com.absinthe.libchecker.domain.snapshot.comparison.model.ComparisonDashboardLabels
import com.absinthe.libchecker.domain.snapshot.comparison.model.ComparisonDashboardState
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonPlan
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonSide
import com.absinthe.libchecker.domain.snapshot.comparison.presentation.ComparisonShareIntentParser
import com.absinthe.libchecker.domain.snapshot.comparison.presentation.SnapshotComparisonViewModel
import com.absinthe.libchecker.domain.snapshot.comparison.ui.view.ComparisonDashboardView
import com.absinthe.libchecker.domain.snapshot.detail.ui.launchSnapshotDetail
import com.absinthe.libchecker.domain.snapshot.detail.ui.view.SnapshotEmptyView
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotListRenderState
import com.absinthe.libchecker.domain.snapshot.list.ui.VF_LIST
import com.absinthe.libchecker.domain.snapshot.list.ui.adapter.SnapshotAdapter
import com.absinthe.libchecker.domain.snapshot.list.usecase.BuildSnapshotItemDisplayDataUseCase
import com.absinthe.libchecker.domain.snapshot.list.usecase.GetSnapshotPackageIconSourcesUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.ui.TimeNodeBottomSheetDialogFragment
import com.absinthe.libchecker.ui.adapter.addSpacingDecoration
import com.absinthe.libchecker.ui.base.BaseActivity
import com.absinthe.libchecker.ui.base.BaseAlertDialogBuilder
import com.absinthe.libchecker.ui.base.LandscapeListLayoutManager
import com.absinthe.libchecker.utils.UiUtils
import com.absinthe.libchecker.utils.extensions.applySystemBarsPadding
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.launchDocument
import com.absinthe.libchecker.utils.extensions.requireAvailableCacheDir
import com.absinthe.libchecker.utils.showToast
import com.absinthe.libchecker.view.app.BlurCoordinatorLayout
import com.absinthe.libchecker.view.app.installAppbarBlur
import com.absinthe.libraries.utils.utils.AntiShakeUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import rikka.widget.borderview.BorderView

const val VF_LOADING = 0
const val VF_LIST = 1

class ComparisonActivity :
  BaseActivity<ActivityComparisonBinding>(),
  MenuProvider {

  override fun inflateBinding(inflater: LayoutInflater) = ActivityComparisonBinding.inflate(inflater)

  private val viewModel: SnapshotComparisonViewModel by viewModel()
  private val getRandomAppIcon: GetRandomAppIconUseCase by inject()
  private val buildSnapshotItemDisplayData: BuildSnapshotItemDisplayDataUseCase by inject()
  private val getSnapshotPackageIconSources: GetSnapshotPackageIconSourcesUseCase by inject()
  private val adapter by lazy(LazyThreadSafetyMode.NONE) {
    SnapshotAdapter(buildSnapshotItemDisplayData)
  }
  private var blurContainer: BlurCoordinatorLayout? = null
  private var archiveChoosingSide = SnapshotComparisonSide.LEFT

  private lateinit var chooseApkResultLauncher: ActivityResultLauncher<Array<String>>

  private val dashboardView by lazy {
    ComparisonDashboardView(
      ContextThemeWrapper(this, R.style.AlbumMaterialCard)
    )
  }
  private val dashboardLabels by lazy(LazyThreadSafetyMode.NONE) {
    ComparisonDashboardLabels(
      timestampTitle = getString(R.string.snapshot_current_timestamp),
      chooseTimestampText = getString(R.string.album_click_to_choose),
      appsCountTitle = getString(R.string.comparison_snapshot_apps_count),
      defaultAppsCountText = DEFAULT_DASHBOARD_APPS_COUNT
    )
  }
  private var dashboardState: ComparisonDashboardState? = null

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    archiveChoosingSide = SnapshotComparisonSide.fromIsLeft(savedInstanceState?.getBoolean(TimeNodeBottomSheetDialogFragment.LEFT, true) ?: true)
    initView()
    registerCallbacks()
    parseIntent(intent)
  }

  override fun onSaveInstanceState(outState: Bundle) {
    outState.putBoolean(TimeNodeBottomSheetDialogFragment.LEFT, archiveChoosingSide == SnapshotComparisonSide.LEFT)
    super.onSaveInstanceState(outState)
  }

  override fun onStart() {
    super.onStart()
    blurContainer?.setBlurEnabled(GlobalValues.isBlurDesign)
  }

  override fun onDestroy() {
    super.onDestroy()
    viewModel.clearSnapshotComparisonArchiveCache(externalCacheDir)
  }

  override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
    menuInflater.inflate(R.menu.comparison_menu, menu)
  }

  override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
    if (menuItem.itemId == R.id.compare) {
      if (binding.vfContainer.displayedChild == VF_LOADING) {
        return false
      }
      if (!viewModel.canCompare()) {
        showToast(R.string.album_item_comparison_invalid_compare)
        return false
      }
      compareSelectedItems()
    }
    return true
  }

  override fun onOptionsItemSelected(item: MenuItem): Boolean {
    if (item.itemId == android.R.id.home) {
      onBackPressedDispatcher.onBackPressed()
    }
    return super.onOptionsItemSelected(item)
  }

  private fun registerCallbacks() {
    supportFragmentManager.setFragmentResultListener(TimeNodeBottomSheetDialogFragment.RESULT, this) { _, result ->
      val side = SnapshotComparisonSide.fromIsLeft(result.getBoolean(TimeNodeBottomSheetDialogFragment.LEFT))
      if (result.containsKey(TimeNodeBottomSheetDialogFragment.TIMESTAMP)) {
        viewModel.selectSnapshot(side, result.getLong(TimeNodeBottomSheetDialogFragment.TIMESTAMP))
        invalidateDashboard()
      } else {
        archiveChoosingSide = side
        chooseApkResultLauncher.launchDocument(
          this,
          arrayOf("application/vnd.android.package-archive", "application/octet-stream")
        )
      }
    }
    chooseApkResultLauncher =
      registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
          return@registerForActivityResult
        }
        viewModel.selectArchive(archiveChoosingSide, uri)
        invalidateDashboard()
      }
  }

  private fun initView() {
    addMenuProvider(this, this, Lifecycle.State.CREATED)
    setSupportActionBar(binding.toolbar)
    blurContainer = binding.container.installAppbarBlur(R.id.vf_container, GlobalValues.isBlurDesign)
    binding.appbar.setLiftOnScrollTargetView(binding.recyclerview)
    binding.appbar.bringToFront()
    supportActionBar?.setDisplayHomeAsUpEnabled(true)
    binding.toolbar.title = getString(R.string.album_item_comparison_title)

    dashboardView.apply {
      layoutParams = ViewGroup.MarginLayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
      )
    }

    binding.apply {
      recyclerview.apply {
        adapter = this@ComparisonActivity.adapter
        applySystemBarsPadding(top = true, bottom = true)
        layoutManager = getSuitableLayoutManager()
        borderVisibilityChangedListener =
          BorderView.OnBorderVisibilityChangedListener { top: Boolean, _: Boolean, _: Boolean, _: Boolean ->
            updateAppbarUnderlap(!top)
          }

        if (itemDecorationCount == 0) {
          addSpacingDecoration(
            resources.getDimension(R.dimen.normal_padding).toInt() / 2,
            RecyclerView.HORIZONTAL
          )
        }
      }
      vfContainer.apply {
        setInAnimation(this@ComparisonActivity, R.anim.anim_fade_in)
        setOutAnimation(this@ComparisonActivity, R.anim.anim_fade_out)
        displayedChild = VF_LIST
      }
      loading.loadingView.setAppIconHighlightProvider { getRandomAppIcon() }
    }

    adapter.apply {
      val emptyView = SnapshotEmptyView(this@ComparisonActivity).apply {
        layoutParams = FrameLayout.LayoutParams(
          FrameLayout.LayoutParams.MATCH_PARENT,
          FrameLayout.LayoutParams.WRAP_CONTENT
        )
      }
      stateView = emptyView
      isUseStateViewSize = true
      isStateViewEnable = true
      setHeaderView(dashboardView)
      setOnItemClickListener { _, view, position ->
        if (AntiShakeUtils.isInvalidClick(view)) {
          return@setOnItemClickListener
        }

        val item = getItem(position)
        lifecycleScope.launch {
          launchSnapshotDetail(this@ComparisonActivity, item)
        }
      }
    }

    viewModel.apply {
      snapshotDiffItemsFlow.onEach {
        adapter.bind(
          SnapshotListRenderState(
            packageIconSources = getSnapshotPackageIconSources(it.map { item -> item.packageName })
          )
        )
        adapter.setList(it)
        flip(VF_LIST)
      }.launchIn(lifecycleScope)
      effect.onEach {
        when (it) {
          is SnapshotComparisonViewModel.Effect.DashboardCountChange -> {
            val side = SnapshotComparisonSide.fromIsLeft(it.isLeft)
            val currentState = dashboardState ?: viewModel.buildDashboardState(dashboardLabels)
            renderDashboardState(
              currentState.withAppsCountText(
                side = side,
                appsCountText = it.snapshotCount.toString(),
                labels = dashboardLabels
              )
            )
          }
        }
      }.launchIn(lifecycleScope)
    }
    invalidateDashboard()
  }

  private fun showTimeNodePicker(side: SnapshotComparisonSide) {
    TimeNodeBottomSheetDialogFragment.comparison(side == SnapshotComparisonSide.LEFT)
      .show(supportFragmentManager, TimeNodeBottomSheetDialogFragment::class.java.name)
  }

  private fun parseIntent(intent: Intent) {
    when (val result = ComparisonShareIntentParser.parse(intent)) {
      ComparisonShareIntentParser.Result.None -> Unit

      ComparisonShareIntentParser.Result.InvalidSharedItems -> {
        showToast(R.string.album_item_comparison_invalid_shared_items)
      }

      is ComparisonShareIntentParser.Result.PackagePair -> {
        result.leftUri?.let {
          viewModel.selectArchive(SnapshotComparisonSide.LEFT, it)
        }
        result.rightUri?.let {
          viewModel.selectArchive(SnapshotComparisonSide.RIGHT, it)
        }
        repeat(result.invalidItemCount) {
          showToast(R.string.album_item_comparison_invalid_shared_items)
        }
        invalidateDashboard()
        compareSelectedItems()
      }
    }
  }

  private fun invalidateDashboard() {
    dashboardView.post {
      val state = viewModel.buildDashboardState(dashboardLabels)
      renderDashboardState(state)
      requestDashboardCount(state, SnapshotComparisonSide.LEFT)
      requestDashboardCount(state, SnapshotComparisonSide.RIGHT)
    }
  }

  private fun requestDashboardCount(
    state: ComparisonDashboardState,
    side: SnapshotComparisonSide
  ) {
    state.getSide(side).dashboardCountTimestamp?.let {
      viewModel.getDashboardCount(it, side == SnapshotComparisonSide.LEFT)
    }
  }

  private fun renderDashboardState(state: ComparisonDashboardState) {
    dashboardState = state
    dashboardView.bind(state) { action ->
      when (action) {
        is ComparisonDashboardAction.SelectSide -> showTimeNodePicker(action.side)
      }
    }
  }

  private fun compareSelectedItems() = lifecycleScope.launch(Dispatchers.IO) {
    var dialog: AlertDialog? = null
    if (viewModel.needsArchivePreparation()) {
      withContext(Dispatchers.Main) {
        dialog = UiUtils.createLoadingDialog(this@ComparisonActivity).also {
          it.show()
        }
      }
    }

    val compareAction = viewModel.buildCompareAction(
      cacheDir = requireAvailableCacheDir(),
      iconSize = resources.getDimensionPixelSize(R.dimen.lib_detail_icon_size)
    )

    withContext(Dispatchers.Main) {
      dialog?.dismiss()
      if (compareAction.hasNotEnoughStorageSpace) {
        showToast(R.string.toast_not_enough_storage_space)
      }
    }

    when (compareAction) {
      is SnapshotComparisonViewModel.CompareAction.Invalid -> {
        withContext(Dispatchers.Main) {
          showToast(R.string.album_item_comparison_invalid_compare)
        }
      }

      is SnapshotComparisonViewModel.CompareAction.Ready -> handleComparePlan(compareAction.plan)
    }
  }

  private suspend fun handleComparePlan(plan: SnapshotComparisonPlan) {
    when (plan) {
      is SnapshotComparisonPlan.TimestampRange -> {
        withContext(Dispatchers.Main) {
          viewModel.compareDiff(plan.previousTimestamp, plan.currentTimestamp)
          flip(VF_LOADING)
        }
      }

      is SnapshotComparisonPlan.ArchivePair -> {
        showArchiveComparison(plan)
      }

      is SnapshotComparisonPlan.SnapshotLists -> {
        flip(VF_LOADING)
        viewModel.compareDiffWithSnapshotList(plan.lists.left, plan.lists.right)
      }
    }
  }

  private suspend fun showArchiveComparison(plan: SnapshotComparisonPlan.ArchivePair) {
    val leftPackage = plan.left.snapshotItem
    val rightPackage = plan.right.snapshotItem
    val leftIcon = plan.left.icon
    val rightIcon = plan.right.icon

    withContext(Dispatchers.Main) {
      if (plan.requiresDifferentPackageConfirmation) {
        BaseAlertDialogBuilder(this@ComparisonActivity)
          .setTitle(R.string.dialog_title_compare_diff_apk)
          .setMessage(R.string.dialog_message_compare_diff_apk)
          .setPositiveButton(android.R.string.ok) { _, _ ->
            navigateToSnapshotDetail(
              leftPackage,
              rightPackage,
              leftIcon,
              rightIcon
            )
          }
          .setNegativeButton(android.R.string.cancel, null)
          .show()
      } else {
        navigateToSnapshotDetail(leftPackage, rightPackage, leftIcon, rightIcon)
      }
    }
  }

  private fun navigateToSnapshotDetail(
    left: SnapshotItem,
    right: SnapshotItem,
    leftIcon: Bitmap,
    rightIcon: Bitmap
  ) {
    lifecycleScope.launch {
      launchSnapshotDetail(this@ComparisonActivity, viewModel.buildSnapshotPairDiff(left, right), getIconsCombo(leftIcon, rightIcon))
    }
  }

  private fun getSuitableLayoutManager(): RecyclerView.LayoutManager {
    return when (resources.configuration.orientation) {
      Configuration.ORIENTATION_PORTRAIT -> LinearLayoutManager(this)
      Configuration.ORIENTATION_LANDSCAPE -> LandscapeListLayoutManager()
      else -> throw IllegalStateException("Wrong orientation at AppListFragment.")
    }
  }

  private fun flip(child: Int) = lifecycleScope.launch(Dispatchers.Main) {
    if (binding.vfContainer.displayedChild == child) {
      return@launch
    }

    binding.vfContainer.displayedChild = child
    updateAppbarUnderlap(binding.recyclerview.canScrollVertically(-1))
  }

  private fun updateAppbarUnderlap(scrolled: Boolean) {
    val underlaps = binding.vfContainer.displayedChild == VF_LIST && scrolled
    blurContainer?.setAppbarContentUnderlap(underlaps)
    if (blurContainer?.blurEnabled != true) binding.appbar.isLifted = underlaps
  }

  private fun getIconsCombo(leftIconOrigin: Bitmap, rightIconOrigin: Bitmap): Bitmap {
    val iconSize = resources.getDimensionPixelSize(R.dimen.lib_detail_icon_size)
    val leftIcon = Bitmap.createBitmap(leftIconOrigin, 0, 0, leftIconOrigin.width / 2, leftIconOrigin.height)
    val rightIcon = Bitmap.createBitmap(rightIconOrigin, rightIconOrigin.width / 2, 0, rightIconOrigin.width / 2, rightIconOrigin.height)
    val comboIcon = createBitmap(iconSize, iconSize)
    val isSameIcon = leftIconOrigin.sameAs(rightIconOrigin)

    Canvas(comboIcon).apply {
      drawBitmap(leftIcon, 0f, 0f, null)
      drawBitmap(rightIcon, iconSize / 2f, 0f, null)
      if (!isSameIcon) {
        drawLine(
          iconSize / 2f,
          0f,
          iconSize / 2f,
          iconSize.toFloat(),
          Paint().apply {
            color = getColorByAttr(com.google.android.material.R.attr.colorOnSurface)
            strokeWidth = 2.dp.toFloat()
          }
        )
      }
    }
    return comboIcon
  }
}

private const val DEFAULT_DASHBOARD_APPS_COUNT = "0"
