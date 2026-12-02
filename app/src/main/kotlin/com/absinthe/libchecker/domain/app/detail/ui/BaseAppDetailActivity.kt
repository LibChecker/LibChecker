package com.absinthe.libchecker.domain.app.detail.ui

import android.content.Intent
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.Toolbar
import androidx.core.os.BundleCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.compat.IntentCompat
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.databinding.ActivityAppDetailBinding
import com.absinthe.libchecker.databinding.LayoutBundleUpButtonBinding
import com.absinthe.libchecker.domain.app.detail.model.DetailExtraBean
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailAppIconDrawableBuilder
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailFeatureController
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailHeaderController
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailListInteractionController
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailPackageComparisonController
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailPackageContentController
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailStateObserverController
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailTabController
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppBundleBottomSheetDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppBundleSheetPosition
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppInfoBottomSheetDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppStatisticAnalysisBottomSheetDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.ComponentMenuDialogFragment
import com.absinthe.libchecker.domain.app.packageinfo.PrepareApkAnalysisPackageUseCase
import com.absinthe.libchecker.domain.app.repository.AppDetailSettingsRepository
import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository
import com.absinthe.libchecker.ui.app.CheckPackageOnResumingActivity
import com.absinthe.libchecker.utils.UiUtils
import com.absinthe.libchecker.utils.extensions.applySystemBarsPadding
import com.absinthe.libchecker.utils.extensions.doOnMainThreadIdle
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.putArguments
import com.absinthe.libchecker.utils.extensions.requireAvailableCacheDir
import com.absinthe.libchecker.utils.extensions.unsafeLazy
import com.absinthe.libchecker.utils.harmony.ApplicationDelegate
import com.absinthe.libchecker.utils.showToast
import java.io.File
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import ohos.bundle.IBundleManager
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel

abstract class BaseAppDetailActivity :
  CheckPackageOnResumingActivity<ActivityAppDetailBinding>(),
  IDetailContainer {

  override fun inflateBinding(inflater: LayoutInflater) = ActivityAppDetailBinding.inflate(inflater)

  protected val viewModel: DetailViewModel by viewModel()
  private val appDetailSettingsRepository: AppDetailSettingsRepository by inject()
  private val appListSettingsRepository: AppListSettingsRepository by inject()
  protected val typeList: List<Int>
    get() = tabController.types

  override var detailFragmentManager: DetailFragmentManager = DetailFragmentManager()

  abstract val apkAnalyticsMode: Boolean
  protected abstract fun loadParentDetail()
  protected open val backToPreviousApp: OnBackPressedCallback? = null

  private var selectedMember: BundleMemberSelection? = null
  protected val bundleMemberName: String? get() = selectedMember?.path?.substringAfterLast('/')
  private var bundleUpButton: LayoutBundleUpButtonBinding? = null
  private var reopenBundleSheet = false
  internal var bundleParentPosition: BundleParentPosition? = null
    private set
  protected val isShowingBundleMember: Boolean get() = selectedMember != null
  private val backToBundle = object : OnBackPressedCallback(false) {
    override fun handleOnBackPressed() = returnToBundle()
  }

  abstract fun getToolbar(): Toolbar

  override fun onApplyContentWindowInsets() {
    binding.root.applySystemBarsPadding(left = true, top = true, right = true)
  }

  private val bundleManager by unsafeLazy { ApplicationDelegate(this).iBundleManager }
  private val appIconDrawableBuilder by unsafeLazy {
    DetailAppIconDrawableBuilder(this)
  }
  private val featureController by unsafeLazy {
    DetailFeatureController(
      activity = this,
      viewModel = viewModel,
      packageInfo = { viewModel.packageInfo },
      apkPreviewInfo = { viewModel.apkPreviewInfo },
      apkAnalyticsMode = { apkAnalyticsMode },
      appIcons = { viewModel.featureState.appIcons },
      appIconDrawables = appIconDrawableBuilder::build
    )
  }
  private val featureListController by unsafeLazy {
    DetailFeatureListController(
      headerContentLayout = binding.headerContentLayout,
      onItemClick = featureController::onItemClick
    )
  }
  private val processBarController by unsafeLazy {
    DetailProcessBarController(
      container = binding.detailToolbarContainer,
      processMode = { appDetailSettingsRepository.processMode },
      hasNonGrantedPermissions = { detailFragmentManager.currentFragment?.hasNonGrantedPermissions() },
      onProcessFilterChanged = { process ->
        listInteractionController.onProcessFilterChanged(process)
      }
    )
  }
  private val abiLabelBinder by unsafeLazy {
    DetailAbiLabelBinder(
      activity = this,
      detailsTitleView = binding.detailsTitle,
      tintAbiLabels = { (appListSettingsRepository.displayOptions and AdvancedOptions.TINT_ABI_LABEL) > 0 }
    )
  }
  private val headerBinder by unsafeLazy {
    DetailHeaderBinder(
      detailsTitleView = binding.detailsTitle,
      collapsedToolbarView = binding.collapsedToolbarTitle,
      blurView = binding.collapsingToolbar,
      onAppInfoClick = ::showAppInfoDialog,
      onPackageSizeClick = { FeaturesDialog.showSplitApksDialog(this, viewModel.loadedPackageSource) }
    )
  }
  internal val appBundleOwner: AppBundleOwner?
    get() = headerBinder.appBundleOwner

  private val headerController by unsafeLazy {
    DetailHeaderController(
      activity = this,
      supportActionBar = { supportActionBar },
      collapsingToolbar = binding.collapsingToolbar,
      headerLayout = binding.headerLayout,
      updateToolbarCollapse = ::updateToolbarCollapse,
      headerBinder = headerBinder,
      viewModel = viewModel,
      coroutineScope = lifecycleScope,
      isDisplayOptionEnabled = { option -> (appListSettingsRepository.displayOptions and option) > 0 },
      harmonyBundleInfo = { packageName ->
        bundleManager?.getBundleInfo(
          packageName,
          IBundleManager.GET_BUNDLE_DEFAULT
        )
      }
    )
  }
  private val tabSpecBuilder by unsafeLazy {
    DetailTabSpecBuilder(this)
  }
  private val tabController: DetailTabController by unsafeLazy {
    DetailTabController(
      activity = this,
      viewPager = binding.viewpager,
      tabLayout = binding.tabLayout,
      onTabSelected = { type ->
        listInteractionController.onDetailTabSelected(type)
        toolbarController.setSelectedType(type)
      },
      onProcessTooltipTextChanged = { tooltipTextRes ->
        toolbarController.updateProcessTooltip(tooltipTextRes)
      }
    )
  }
  private val listInteractionController: DetailListInteractionController by unsafeLazy {
    DetailListInteractionController(
      viewModel = viewModel,
      detailFragmentManager = detailFragmentManager,
      appDetailSettingsRepository = appDetailSettingsRepository,
      selectedType = { tabController.selectedType },
      processBarController = processBarController,
      coroutineScope = lifecycleScope,
      onCurrentItemsCountChanged = { count ->
        binding.tsComponentCount.setText(count.toString())
      }
    )
  }
  private val packageContentController by unsafeLazy {
    DetailPackageContentController(
      viewModel = viewModel,
      coroutineScope = lifecycleScope,
      tabSpecBuilder = tabSpecBuilder,
      tabController = tabController,
      currentUiGeneration = { packageUiGeneration },
      staticLibraryTitle = { getText(R.string.ref_category_static) },
      onStaticTabsResolved = {
        staticTabsResolved = true
        if (didBindTabs) {
          if (bundleParentPosition?.tab != STATIC || !restoreBundleParentTab()) onStaticTabsResolved()
        }
      },
      onPostPackageInfoAvailable = {
        didBindTabs = true
        if (!restoreBundleParentTab()) onPostPackageInfoAvailable()
      }
    )
  }
  private val toolbarController by unsafeLazy {
    DetailToolbarController(
      toolbarView = binding.rvToolbar,
      appBarLayout = binding.headerLayout,
      onSortClick = { listInteractionController.toggleSortMode() },
      onAdvancedMenuClick = {
        val tag = ComponentMenuDialogFragment::class.java.name
        if (supportFragmentManager.findFragmentByTag(tag) == null) {
          ComponentMenuDialogFragment().show(supportFragmentManager, tag)
        }
      },
      onOnlineRuleAnalysisClick = ::showOnlineRuleAnalysisDialog,
      onQuickLaunchClick = {
        if (viewModel.isPackageInfoAvailable()) {
          showAppInfoDialog(viewModel.packageInfo.packageName)
        }
      },
      onProcessClick = { listInteractionController.toggleProcessMode() }
    )
  }
  private val menuController by unsafeLazy {
    DetailMenuController(
      context = this,
      toolbar = binding.toolbar,
      onNavigateUp = { onBackPressedDispatcher.onBackPressed() },
      onQueryTextChanged = { text -> listInteractionController.onSearchTextChanged(text) }
    )
  }
  private val packageComparisonController by unsafeLazy {
    DetailPackageComparisonController(
      activity = this,
      viewModel = viewModel,
      toolbarController = toolbarController,
      coroutineScope = lifecycleScope,
      currentUiGeneration = { packageUiGeneration }
    )
  }
  private val stateObserverController by unsafeLazy {
    DetailStateObserverController(
      viewModel = viewModel,
      coroutineScope = lifecycleScope,
      onItemsCountChanged = { live -> listInteractionController.onItemsCountChanged(live) },
      onProcessToolIconVisibilityChanged = toolbarController::setProcessActionVisible,
      onOnlineRuleAnalysisVisibilityChanged = toolbarController::setOnlineRuleAnalysisVisible,
      onProcessMapChanged = processBarController::setData,
      onFeatureAdded = { feature ->
        featureController.build(feature, featureListController.itemCount)?.let { featureListController.addItem(it) }
      },
      onFeatureLoadingChanged = { loading ->
        featureListController.setLoading(loading)
        if (loading) {
          doOnMainThreadIdle {
            featureListController.attachWithAnimation()
          }
        }
      },
      onAbiBundleChanged = { abi, abiSet ->
        initAbiView(abi, abiSet)
        doOnMainThreadIdle {
          featureListController.attachWithAnimation()
        }
      }
    )
  }

  protected var loadedApkPath: String? = null
    private set
  private var loadingDialog: AlertDialog? = null
  protected var isHarmonyMode = false
    private set
  private var packageUiGeneration = 0
  private var didBindTabs = false
  protected var staticTabsResolved = false
    private set

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    binding.viewpager.isSaveEnabled = false
    addMenuProvider(menuController, this, Lifecycle.State.CREATED)
    setSupportActionBar(getToolbar())
    binding.toolbar.isBackInvokedCallbackEnabled = false
    supportActionBar?.apply {
      setDisplayHomeAsUpEnabled(true)
      setDisplayShowHomeEnabled(true)
    }
    backToPreviousApp?.let { onBackPressedDispatcher.addCallback(this, it) }
    onBackPressedDispatcher.addCallback(this, backToBundle)
    onBackPressedDispatcher.addCallback(this, menuController.backFromSearch)
    stateObserverController.observe()
    lifecycleScope.launch {
      viewModel.apkAnalysisPackageResults.collect { load ->
        if (apkAnalyticsMode) onApkFileLoaded(load.result)
      }
    }
  }

  protected fun restoreDetail(savedInstanceState: Bundle?) {
    isHarmonyMode = savedInstanceState?.getBoolean(STATE_HARMONY) == true
    val member = savedInstanceState?.let { BundleCompat.getParcelable(it, STATE_MEMBER, BundleMemberSelection::class.java) }
    reopenBundleSheet = savedInstanceState?.getBoolean(STATE_REOPEN_BUNDLE) == true
    bundleParentPosition = savedInstanceState?.let { BundleCompat.getParcelable(it, STATE_BUNDLE_PARENT, BundleParentPosition::class.java) }
    if (savedInstanceState != null && member == null && apkAnalyticsMode) {
      val uri = if (intent.action == Intent.ACTION_SEND) IntentCompat.getParcelableExtra<Uri>(intent, Intent.EXTRA_STREAM) else intent.data
      if (uri != null && viewModel.loadedPackageSource == uri.toString()) viewModel.retainBundleArchiveParent()
    }
    if (member == null) loadParentDetail() else showBundleMember(member)
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putParcelable(STATE_MEMBER, selectedMember)
    outState.putBoolean(STATE_REOPEN_BUNDLE, reopenBundleSheet)
    val openSheet = supportFragmentManager.findFragmentByTag(AppBundleBottomSheetDialogFragment::class.java.name)
    val parent = bundleParentPosition ?: openSheet?.let { BundleParentPosition(tabController.selectedType, null) }
    outState.putParcelable(STATE_BUNDLE_PARENT, parent)
    outState.putBoolean(STATE_HARMONY, isHarmonyMode)
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    replaceDetailIntent(intent)
  }

  protected fun replaceDetailIntent(intent: Intent, harmonyMode: Boolean = false) {
    isHarmonyMode = harmonyMode
    setIntent(intent)
    viewModel.discardBundleParent()
    clearBundleMember()
    reopenBundleSheet = false
    bundleParentPosition = null
    loadParentDetail()
  }

  internal fun openBundleMember(file: File, owner: AppBundleOwner, sheet: AppBundleSheetPosition? = null) {
    openBundleMember(file, owner, BundleParentPosition(tabController.selectedType, sheet))
  }

  internal fun openBundleMember(file: File, owner: AppBundleOwner, parent: BundleParentPosition) {
    // Keep one detail host and one return target, even when a package links back to another detail page.
    if (isShowingBundleMember || viewModel.loadedPackageSource == null) return
    bundleParentPosition = parent
    viewModel.retainBundleArchiveParent()
    showBundleMember(BundleMemberSelection.from(file, owner))
  }

  private fun showBundleMember(member: BundleMemberSelection) {
    selectedMember = member
    backToBundle.isEnabled = true
    val file = File(member.path)
    binding.collapsedToolbarTitle.visibility = View.GONE
    val button = LayoutBundleUpButtonBinding.inflate(layoutInflater, binding.toolbar, true)
    bundleUpButton = button
    bindBundleUpButton(button, member.ownerName, member.ownerIcon, file.name, ::returnToBundle)
    binding.headerLayout.setExpanded(true, false)
    loadApkFile(Uri.fromFile(file), file.name)
  }

  private fun clearBundleMember() {
    menuController.collapseActionView()
    dismissLoadingDialog()
    selectedMember = null
    backToBundle.isEnabled = false
    bundleUpButton?.let {
      binding.toolbar.removeView(it.root)
      bundleUpButton = null
      binding.collapsedToolbarTitle.visibility = View.VISIBLE
      supportActionBar?.setDisplayHomeAsUpEnabled(true)
      supportActionBar?.setDisplayShowTitleEnabled(true)
      binding.headerLayout.setExpanded(true, false)
    }
  }

  private fun returnToBundle() {
    clearBundleMember()
    reopenBundleSheet = true
    loadParentDetail()
  }

  private fun showPendingBundleSheet() {
    if (!reopenBundleSheet || supportFragmentManager.isStateSaved) return
    val source = viewModel.loadedPackageSource ?: return
    reopenBundleSheet = false
    FeaturesDialog.showSplitApksDialog(this, source, bundleParentPosition?.sheet)
    if (bundleParentPosition?.tab == null) bundleParentPosition = null
  }

  private fun restoreBundleParentTab(): Boolean {
    if (isShowingBundleMember) return false
    val parent = bundleParentPosition ?: return false
    val tab = parent.tab ?: return false
    val position = typeList.indexOf(tab)
    if (position < 0 && tab == STATIC && !staticTabsResolved) return true
    if (position >= 0) binding.viewpager.setCurrentItem(position, false)
    bundleParentPosition = if (reopenBundleSheet) parent.copy(tab = null) else null
    return true
  }

  override fun onPostResume() {
    super.onPostResume()
    showPendingBundleSheet()
  }

  override fun onResume() {
    super.onResume()
    viewModel.refreshOnlineStatisticRulesAvailability()
  }

  override fun onRequiredPackageUnavailable() {
    val previous = backToPreviousApp
    when {
      isShowingBundleMember -> returnToBundle()
      previous?.isEnabled == true -> previous.handleOnBackPressed()
      else -> super.onRequiredPackageUnavailable()
    }
  }

  override fun onDestroy() {
    dismissLoadingDialog()
    tabController.reset()
    toolbarController.release()
    headerController.release()
    super.onDestroy()
  }

  protected fun loadApkFile(uri: Uri, displayName: String? = null) {
    showLoadingDialog()
    viewModel.loadApkAnalysisPackage(requireAvailableCacheDir(), uri, displayName)
  }

  protected fun showLoadingDialog() {
    loadedApkPath = null
    isPackageReady = false
    dismissLoadingDialog()
    loadingDialog = UiUtils.createLoadingDialog(this).also { it.show() }
  }

  protected fun dismissLoadingDialog() {
    loadingDialog?.dismiss()
    loadingDialog = null
  }

  private fun onApkFileLoaded(result: PrepareApkAnalysisPackageUseCase.Result) {
    dismissLoadingDialog()
    loadedApkPath = result.file?.path
    when (result) {
      is PrepareApkAnalysisPackageUseCase.Result.Available -> {
        isPackageReady = true
        onPackageInfoAvailable(result.packageInfo, null)
      }

      is PrepareApkAnalysisPackageUseCase.Result.InvalidPackage, PrepareApkAnalysisPackageUseCase.Result.Unreadable -> {
        showToast(R.string.toast_use_another_file_manager)
        if (isShowingBundleMember) returnToBundle() else finish()
      }

      PrepareApkAnalysisPackageUseCase.Result.NotEnoughStorage -> {
        showToast(R.string.toast_not_enough_storage_space)
        if (isShowingBundleMember) returnToBundle() else finish()
      }
    }
  }

  protected fun onPackageInfoAvailable(packageInfo: PackageInfo, extraBean: DetailExtraBean?) {
    val uiGeneration = ++packageUiGeneration
    staticTabsResolved = false
    didBindTabs = false
    val showHarmony = isHarmonyMode && !isShowingBundleMember
    tabController.reset()
    featureListController.reset()
    toolbarController.reset()
    viewModel.reset()
    val apkPreviewInfo = viewModel.apkPreviewInfo

    viewModel.initPackageInfo(packageInfo)
    if (apkPreviewInfo != null) {
      viewModel.initAbiInfo(apkPreviewInfo)
    } else {
      viewModel.initAbiInfo(packageInfo, apkAnalyticsMode)
    }

    val headerResult = headerController.bind(
      packageInfo = packageInfo,
      extraBean = extraBean,
      isHarmonyMode = showHarmony,
      apkAnalyticsMode = apkAnalyticsMode,
      renderId = uiGeneration
    ) ?: return
    val packageName = headerResult.packageName

    toolbarController.setupBaseActions(
      showHarmonyToggle = extraBean?.variant == Constants.VARIANT_HAP,
      onHarmonyToggle = {
        isHarmonyMode = !isHarmonyMode
        onPackageInfoAvailable(packageInfo, extraBean)
      }
    )
    if (apkAnalyticsMode && !viewModel.isApkPreview && !isShowingBundleMember) {
      packageComparisonController.setupIfAvailable(packageName, uiGeneration)
    }

    packageContentController.bind(
      packageInfo = packageInfo,
      extraBean = extraBean,
      packageName = packageName,
      isHarmonyMode = showHarmony,
      uiGeneration = uiGeneration
    )
    showPendingBundleSheet()
  }

  protected open fun onPostPackageInfoAvailable() {}

  private fun updateToolbarCollapse(fraction: Float) {
    val button = bundleUpButton
    if (button == null) binding.collapsedToolbarTitle.updateCollapseFraction(fraction) else button.bundleUpLabels.setCollapseFraction(fraction)
  }

  protected open fun onStaticTabsResolved() {}

  private fun showAppInfoDialog(packageName: String) {
    AppInfoBottomSheetDialogFragment()
      .putArguments(EXTRA_PACKAGE_NAME to packageName)
      .show(supportFragmentManager, AppInfoBottomSheetDialogFragment::class.java.name)
  }

  override fun collapseAppBar() {
    binding.headerLayout.setExpanded(false, true)
  }

  private fun showOnlineRuleAnalysisDialog() {
    if (!viewModel.isPackageInfoAvailable()) return
    val tag = AppStatisticAnalysisBottomSheetDialogFragment::class.java.name
    if (supportFragmentManager.findFragmentByTag(tag) != null) return
    AppStatisticAnalysisBottomSheetDialogFragment().show(supportFragmentManager, tag)
  }

  private fun initAbiView(abi: Int, abiSet: Collection<Int>) {
    val abiLabelData = viewModel.buildAppDetailAbiLabelData(
      abi = abi,
      abiSet = abiSet,
      apkAnalyticsMode = apkAnalyticsMode
    )
    lifecycleScope.launch {
      viewModel.featureState.set64Bit(abiLabelData.is64Bit)
    }

    abiLabelBinder.bind(abiLabelData)
  }

  private companion object {
    const val STATE_MEMBER = "detail_bundle_member"
    const val STATE_REOPEN_BUNDLE = "detail_reopen_bundle"
    const val STATE_BUNDLE_PARENT = "detail_bundle_parent_position"
    const val STATE_HARMONY = "detail_harmony_mode"
  }
}

@Parcelize
internal data class BundleParentPosition(val tab: Int?, val sheet: AppBundleSheetPosition?) : Parcelable
