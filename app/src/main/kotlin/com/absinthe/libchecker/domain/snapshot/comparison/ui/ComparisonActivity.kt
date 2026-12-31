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
import androidx.core.graphics.createBitmap
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.absinthe.libchecker.R
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.databinding.ActivityComparisonBinding
import com.absinthe.libchecker.domain.app.list.GetRandomAppIconUseCase
import com.absinthe.libchecker.domain.snapshot.comparison.archive.ArchiveSnapshotItem
import com.absinthe.libchecker.domain.snapshot.comparison.model.ComparisonDashboardAction
import com.absinthe.libchecker.domain.snapshot.comparison.model.ComparisonDashboardLabels
import com.absinthe.libchecker.domain.snapshot.comparison.model.ComparisonDashboardState
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonPlan
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonSide
import com.absinthe.libchecker.domain.snapshot.comparison.presentation.SnapshotComparisonViewModel
import com.absinthe.libchecker.domain.snapshot.comparison.presentation.SnapshotComparisonViewModel.ComparisonResult
import com.absinthe.libchecker.domain.snapshot.comparison.ui.ComparisonShareIntentParser
import com.absinthe.libchecker.domain.snapshot.comparison.ui.view.ComparisonDashboardView
import com.absinthe.libchecker.domain.snapshot.detail.ui.launchSnapshotDetail
import com.absinthe.libchecker.domain.snapshot.detail.ui.view.SnapshotEmptyView
import com.absinthe.libchecker.domain.snapshot.display.BuildSnapshotItemDisplayDataUseCase
import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotListRenderState
import com.absinthe.libchecker.domain.snapshot.list.ui.VF_LIST
import com.absinthe.libchecker.domain.snapshot.list.ui.adapter.SnapshotAdapter
import com.absinthe.libchecker.domain.snapshot.list.usecase.GetSnapshotPackageIconSourcesUseCase
import com.absinthe.libchecker.domain.snapshot.timenode.ui.TimeNodeBottomSheetDialogFragment
import com.absinthe.libchecker.ui.adapter.addSpacingDecoration
import com.absinthe.libchecker.ui.base.BaseActivity
import com.absinthe.libchecker.ui.base.BaseAlertDialogBuilder
import com.absinthe.libchecker.ui.base.LandscapeListLayoutManager
import com.absinthe.libchecker.utils.UiUtils
import com.absinthe.libchecker.utils.extensions.applySystemBarsPadding
import com.absinthe.libchecker.utils.extensions.dp
import com.absinthe.libchecker.utils.extensions.fullWidthParams
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.isRepeatedClick
import com.absinthe.libchecker.utils.extensions.launchDocument
import com.absinthe.libchecker.utils.showToast
import com.absinthe.libchecker.view.app.BlurCoordinatorLayout
import com.absinthe.libchecker.view.app.installAppbarBlur
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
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

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    archiveChoosingSide = SnapshotComparisonSide.fromIsLeft(savedInstanceState?.getBoolean(TimeNodeBottomSheetDialogFragment.LEFT, true) ?: true)
    initView()
    registerCallbacks()
    if (viewModel.acceptInitialIntent()) parseIntent(intent)
  }

  override fun onSaveInstanceState(outState: Bundle) {
    outState.putBoolean(TimeNodeBottomSheetDialogFragment.LEFT, archiveChoosingSide == SnapshotComparisonSide.LEFT)
    super.onSaveInstanceState(outState)
  }

  override fun onBlurDesignChanged(enabled: Boolean) {
    blurContainer?.setBlurEnabled(enabled)
  }

  override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
    menuInflater.inflate(R.menu.comparison_menu, menu)
  }

  override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
    if (menuItem.itemId == R.id.compare) {
      if (binding.vfContainer.displayedChild == VF_LOADING) {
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
        viewModel.selectArchive(archiveChoosingSide, uri.asArchiveDocument())
      }
  }

  private fun initView() {
    addMenuProvider(this, this, Lifecycle.State.CREATED)
    setSupportActionBar(binding.toolbar)
    blurContainer = binding.container.installAppbarBlur(R.id.vf_container, appearanceSettings.isBlurDesign)
    binding.appbar.setLiftOnScrollTargetView(binding.recyclerview)
    binding.appbar.bringToFront()
    supportActionBar?.setDisplayHomeAsUpEnabled(true)
    binding.toolbar.title = getString(R.string.album_item_comparison_title)

    dashboardView.apply {
      layoutParams = fullWidthParams(ViewGroup::MarginLayoutParams)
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
        layoutParams = fullWidthParams(FrameLayout::LayoutParams)
      }
      stateView = emptyView
      isUseStateViewSize = true
      isStateViewEnable = true
      setHeaderView(dashboardView)
      setOnItemClickListener { _, view, position ->
        if (view.isRepeatedClick()) {
          return@setOnItemClickListener
        }

        val item = getItem(position)
        lifecycleScope.launch {
          launchSnapshotDetail(this@ComparisonActivity, item)
        }
      }
    }

    lifecycleScope.launch {
      repeatOnLifecycle(Lifecycle.State.STARTED) {
        viewModel.dashboard(dashboardLabels).collect(::renderDashboardState)
      }
    }
    lifecycleScope.launch {
      repeatOnLifecycle(Lifecycle.State.RESUMED) {
        viewModel.comparison.collectLatest(::renderComparison)
      }
    }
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
          viewModel.selectArchive(SnapshotComparisonSide.LEFT, it.asArchiveDocument())
        }
        result.rightUri?.let {
          viewModel.selectArchive(SnapshotComparisonSide.RIGHT, it.asArchiveDocument())
        }
        repeat(result.invalidItemCount) {
          showToast(R.string.album_item_comparison_invalid_shared_items)
        }
        compareSelectedItems()
      }
    }
  }

  private fun renderDashboardState(state: ComparisonDashboardState) {
    dashboardView.bind(state) { action ->
      when (action) {
        is ComparisonDashboardAction.SelectSide -> showTimeNodePicker(action.side)
      }
    }
  }

  internal fun compareSnapshots(from: Long, to: Long) {
    viewModel.selectSnapshot(SnapshotComparisonSide.LEFT, from)
    viewModel.selectSnapshot(SnapshotComparisonSide.RIGHT, to)
    compareSelectedItems()
  }

  internal val comparisonIdle get() = viewModel.comparison.value == ComparisonResult.Idle
  private var displayedRows: ComparisonResult.Rows? = null
  internal val displayedDiffCount get() = displayedRows?.takeIf { it === viewModel.comparison.value }?.items?.size

  private fun compareSelectedItems() {
    viewModel.compare(resources.getDimensionPixelSize(R.dimen.lib_detail_icon_size))
  }

  private suspend fun renderComparison(result: ComparisonResult) {
    displayedRows = null
    if (result !is ComparisonResult.Rows) flip(if (result == ComparisonResult.Loading) VF_LOADING else VF_LIST)
    when (result) {
      ComparisonResult.Loading -> adapter.setList(emptyList())

      ComparisonResult.Idle -> adapter.setList(emptyList())

      is ComparisonResult.Rows -> {
        val icons = getSnapshotPackageIconSources(result.items.map { it.packageName })
        adapter.bind(SnapshotListRenderState(packageIconSources = icons))
        adapter.setList(result.items)
        displayedRows = result
        flip(VF_LIST)
      }

      is ComparisonResult.Failed -> {
        showToast(if (result.insufficientSpace) R.string.toast_not_enough_storage_space else R.string.album_item_comparison_invalid_compare)
        viewModel.dismiss(result)
      }

      is ComparisonResult.PairReady -> {
        val plan = result.plan
        if (plan.requiresDifferentPackageConfirmation) {
          val dialog = BaseAlertDialogBuilder(this)
            .setTitle(R.string.dialog_title_compare_diff_apk)
            .setMessage(R.string.dialog_message_compare_diff_apk)
            .setPositiveButton(android.R.string.ok) { _, _ -> viewModel.confirm(result) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> viewModel.dismiss(result) }
            .setOnCancelListener { viewModel.dismiss(result) }
            .show()
          try {
            awaitCancellation()
          } finally {
            dialog.dismiss()
          }
        }
        val leftIcon = (plan.left as? ArchiveSnapshotItem)?.icon
        val rightIcon = (plan.right as? ArchiveSnapshotItem)?.icon
        launchSnapshotDetail(
          this,
          viewModel.buildSnapshotPairDiff(plan.left.snapshotItem, plan.right.snapshotItem),
          if (leftIcon != null && rightIcon != null) getIconsCombo(leftIcon, rightIcon) else null
        )
        viewModel.dismiss(result)
      }
    }
  }

  private fun getSuitableLayoutManager(): RecyclerView.LayoutManager {
    return when (resources.configuration.orientation) {
      Configuration.ORIENTATION_PORTRAIT -> LinearLayoutManager(this)
      Configuration.ORIENTATION_LANDSCAPE -> LandscapeListLayoutManager()
      else -> throw IllegalStateException("Wrong orientation at AppListFragment.")
    }
  }

  private fun flip(child: Int) {
    if (binding.vfContainer.displayedChild == child) {
      return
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
