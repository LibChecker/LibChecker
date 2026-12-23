package com.absinthe.libchecker.domain.app.detail.ui

import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.view.LayoutInflater
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.Toolbar
import androidx.core.os.BundleCompat
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.R
import com.absinthe.libchecker.compat.IntentCompat
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.databinding.ActivityAppDetailBinding
import com.absinthe.libchecker.databinding.LayoutBundleUpButtonBinding
import com.absinthe.libchecker.domain.app.detail.header.GetHarmonyBundleInfoUseCase
import com.absinthe.libchecker.domain.app.detail.model.DetailExtraBean
import com.absinthe.libchecker.domain.app.detail.navigation.DetailScrollAnchor
import com.absinthe.libchecker.domain.app.detail.navigation.DetailTabNavigation
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.presentation.DetailAnalysisState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailAnalysisTarget
import com.absinthe.libchecker.domain.app.detail.presentation.DetailFilterState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel
import com.absinthe.libchecker.domain.app.detail.ui.base.BaseDetailFragment
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailAppIconDrawableBuilder
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailFeatureController
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailHeaderController
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailListInteractionController
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailPackageComparisonController
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailPackageContentController
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailStateObserverController
import com.absinthe.libchecker.domain.app.detail.ui.controller.DetailTabController
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AlternativeLaunchBSDFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppBundleSheetPosition
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppInfoBottomSheetDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppInfoPackageShareController
import com.absinthe.libchecker.domain.app.detail.ui.dialog.AppStatisticAnalysisBottomSheetDialogFragment
import com.absinthe.libchecker.domain.app.detail.ui.dialog.ComponentMenuDialogFragment
import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository
import com.absinthe.libchecker.ui.app.CheckPackageOnResumingActivity
import com.absinthe.libchecker.utils.UiUtils
import com.absinthe.libchecker.utils.extensions.applySystemBarsPadding
import com.absinthe.libchecker.utils.extensions.copyToClipboard
import com.absinthe.libchecker.utils.extensions.doOnMainThreadIdle
import com.absinthe.libchecker.utils.extensions.getColorByAttr
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.putArguments
import com.absinthe.libchecker.utils.extensions.requireAvailableCacheDir
import com.absinthe.libchecker.utils.extensions.unsafeLazy
import com.absinthe.libchecker.utils.showToast
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel

abstract class BaseAppDetailActivity : CheckPackageOnResumingActivity<ActivityAppDetailBinding>() {

  override fun inflateBinding(inflater: LayoutInflater) = ActivityAppDetailBinding.inflate(inflater)

  private val packageShareController = AppInfoPackageShareController(this)
  internal val iconShare by unsafeLazy { DetailIconShare(this, viewModel) }
  private var pendingIcon: Uri? = null
  private val saveIconDocument = registerForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { destination ->
    val source = pendingIcon
    pendingIcon = null
    if (source != null && destination != null) exportDetailIcon(source, destination)
  }
  protected val viewModel: DetailViewModel by viewModel()
  private val appListSettingsRepository: AppListSettingsRepository by inject()
  private val getHarmonyBundleInfo: GetHarmonyBundleInfoUseCase by inject()

  abstract val apkAnalyticsMode: Boolean
  protected abstract fun loadParentDetail()
  protected open val backToPreviousApp: OnBackPressedCallback? = null

  private var selectedMember: BundleMemberSelection? = null
  private data class RestoringMember(val selection: BundleMemberSelection, val page: DetailPageState?)

  private var restoringMember: RestoringMember? = null
  protected val bundleMemberName: String? get() = (selectedMember ?: restoringMember?.selection)?.path?.substringAfterLast('/')
  private var bundleUpButton: LayoutBundleUpButtonBinding? = null
  private var reopenBundleSheet = false
  internal var bundleParentPosition: BundleParentPosition? = null
    private set
  protected val isShowingBundleMember: Boolean get() = selectedMember != null
  private val backToBundle = object : OnBackPressedCallback(false) {
    override fun handleOnBackPressed() = returnToBundle()
  }

  fun getToolbar(): Toolbar = binding.toolbar

  override fun onApplyContentWindowInsets() {
    binding.root.applySystemBarsPadding(left = true, top = true, right = true)
  }

  private val appIconDrawableBuilder by unsafeLazy {
    DetailAppIconDrawableBuilder(this)
  }
  private val featureController by unsafeLazy {
    DetailFeatureController(
      activity = this,
      viewModel = viewModel,
      packageInfo = { viewModel.packageInfo },
      apkAnalyticsMode = { apkAnalyticsMode },
      appIcons = { viewModel.featureState.appIcons },
      appIconDrawables = appIconDrawableBuilder::build
    )
  }
  private val featureListController by unsafeLazy {
    DetailFeatureListController(
      headerContentLayout = binding.headerContentLayout,
      onItemClick = { if (viewModel.isPackageInfoAvailable()) featureController.onItemClick(it) }
    )
  }
  private val processBarController by unsafeLazy {
    DetailProcessBarController(
      container = binding.detailToolbarContainer,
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
      getHarmonyBundleInfo = getHarmonyBundleInfo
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
      onTabSelected = { owner, type -> if (owner == viewModel.tabs.session) viewModel.tabs.select(type) }
    )
  }
  private val listInteractionController: DetailListInteractionController by unsafeLazy {
    DetailListInteractionController(
      viewModel = viewModel,
      notGrantedLabel = getString(R.string.permission_not_granted),
      notGrantedColor = getColorByAttr(androidx.appcompat.R.attr.colorError),
      processBarController = processBarController,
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
      staticLibraryTitle = { getText(R.string.ref_category_static) }
    )
  }
  private val toolbarController by unsafeLazy {
    DetailToolbarController(
      toolbarView = binding.rvToolbar,
      onOnlineRuleAnalysisClick = ::showOnlineRuleAnalysisDialog
    )
  }
  private val menuController by unsafeLazy {
    DetailMenuController(
      context = this,
      toolbar = binding.toolbar,
      onNavigateUp = { onBackPressedDispatcher.onBackPressed() },
      currentQuery = { viewModel.filters.state.value.query },
      onQueryTextChanged = { text -> listInteractionController.onSearchTextChanged(text) }
    )
  }
  private val packageComparisonController by unsafeLazy {
    DetailPackageComparisonController(
      activity = this,
      viewModel = viewModel,
      toolbarController = toolbarController,
      coroutineScope = lifecycleScope,
      currentUiGeneration = { viewModel.tabs.session }
    )
  }
  private val stateObserverController by unsafeLazy {
    DetailStateObserverController(
      viewModel = viewModel,
      coroutineScope = lifecycleScope,
      onFiltersChanged = {
        listInteractionController.render()
      },
      onOnlineRuleAnalysisVisibilityChanged = toolbarController::setOnlineRuleAnalysisVisible,
      onFeatureAdded = { feature ->
        featureController.build(feature, featureListController.itemCount)?.let {
          featureListController.addItem(it)
          if (featureListController.itemCount == 1) featureListController.attachWithAnimation()
        }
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
  private var pendingTabState: DetailPageState? = null

  internal fun bindFeatureDialog(dialog: AlertDialog) {
    val owner = viewModel.analysisId
    val lifetime = lifecycleScope.launch {
      try {
        viewModel.analysisState.first { viewModel.analysisId != owner }
      } finally {
        dialog.dismiss()
      }
    }
    dialog.setOnDismissListener { lifetime.cancel() }
  }

  protected fun prepareInstallationReload() {
    pendingTabState = currentPage()
    // Close one-shot results before their reader is cancelled. Source-aware sheets
    // rebind on the next package, and document transfers belong to the host.
    for (fragment in supportFragmentManager.fragments) {
      if (fragment is BaseDetailFragment<*>) {
        // ELF, signature, library and permission sheets belong to the outgoing tab.
        fragment.childFragmentManager.fragments.filterIsInstance<DialogFragment>().forEach { it.dismissAllowingStateLoss() }
      } else if (fragment is AppStatisticAnalysisBottomSheetDialogFragment ||
        fragment is AppInfoBottomSheetDialogFragment || fragment is AlternativeLaunchBSDFragment
      ) {
        fragment.dismissAllowingStateLoss()
      }
    }
  }

  internal open fun initialPage(intent: Intent): DetailPageState? = null

  internal fun currentPage(): DetailPageState? {
    restoringMember?.let { return it.page }
    pendingTabState?.let { return it }
    val source = viewModel.loadedPackageSource ?: return null
    val tabs = viewModel.tabs.state.value
    return DetailPageState(source, tabs.navigation, tabs.selectedAbi, viewModel.filters.state.value, viewModel.tabs.anchors.toMap())
  }

  protected abstract fun onDetailCreated(savedInstanceState: Bundle?)
  protected abstract fun fallbackSource(): String?
  internal abstract fun prepareLaunch(fallback: String?): Boolean
  private var restoreViews = false

  final override fun onCreate(savedInstanceState: Bundle?) {
    var fallback: String? = null
    val state = DetailSavedState.compatible(savedInstanceState, applicationInfo.sourceDir) { fallback = it }
    val canOpen = prepareLaunch(fallback)
    restoreViews = state != null
    super.onCreate(state)
    if (!canOpen) {
      finish()
      return
    }
    pendingIcon = state?.getString("pending_icon")?.let(Uri::parse)
    packageShareController.bind(viewModel.packageOperations, state)
    binding.viewpager.isSaveEnabled = false
    binding.advancedMenu.setOnClickListener {
      val tag = ComponentMenuDialogFragment::class.java.name
      if (!supportFragmentManager.isStateSaved && supportFragmentManager.findFragmentByTag(tag) == null) {
        ComponentMenuDialogFragment().showNow(supportFragmentManager, tag)
      }
    }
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
    onDetailCreated(state)
    attaching = state != null
    restoreDetail(state)
    attaching = false
    lifecycleScope.launch {
      viewModel.analysisState.collect { result ->
        if (result !== viewModel.analysisState.value || isFinishing || isDestroyed) return@collect
        val target = result.target ?: return@collect
        val expectsApkMode = target !is DetailAnalysisTarget.Installed
        if (expectsApkMode != apkAnalyticsMode) return@collect
        when (result) {
          is DetailAnalysisState.Ready -> {
            dismissLoadingDialog()
            if (result.target is DetailAnalysisTarget.Installed) {
              onInstalledReady(result.info)
            } else {
              loadedApkPath = viewModel.apkAnalysisPath
              isPackageReady = loadedApkPath != null
              onPackageInfoAvailable(result.info, null)
            }
          }

          is DetailAnalysisState.Loading -> {
            iconShare.cancel()
            stateObserverController.clearFeatures()
            featureListController.reset()
            toolbarController.reset()
            tabController.reset()
          }

          is DetailAnalysisState.Failed -> handleFailure(result)

          DetailAnalysisState.Idle -> Unit
        }
      }
    }
  }

  protected var attaching = false
    private set

  protected open fun onInstalledReady(info: PackageInfo) = Unit
  protected open fun onInstalledFailure(archived: Boolean) = Unit

  override fun onRestoreInstanceState(savedInstanceState: Bundle) {
    if (restoreViews) super.onRestoreInstanceState(savedInstanceState)
  }

  private fun restoreDetail(savedInstanceState: Bundle?) {
    pendingTabState = if (savedInstanceState == null) initialPage(intent) else BundleCompat.getParcelable(savedInstanceState, STATE_TAB_STATE, DetailPageState::class.java)
    isHarmonyMode = savedInstanceState?.getBoolean(STATE_HARMONY) == true
    val member = savedInstanceState?.let { BundleCompat.getParcelable(it, STATE_MEMBER, BundleMemberSelection::class.java) }
    reopenBundleSheet = savedInstanceState?.getBoolean(STATE_REOPEN_BUNDLE) == true
    bundleParentPosition = savedInstanceState?.let { BundleCompat.getParcelable(it, STATE_BUNDLE_PARENT, BundleParentPosition::class.java) }
    if (member != null && viewModel.canReattach(Uri.fromFile(File(member.path)).toString())) {
      showBundleMember(member)
      return
    }
    if (member != null) {
      // A fresh process has no parent archive. Resolve the member against the newly loaded parent.
      restoringMember = RestoringMember(member, pendingTabState)
      pendingTabState = bundleParentPosition?.page
    }
    loadParentDetail()
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putString("pending_icon", pendingIcon?.toString())
    packageShareController.save(outState)
    DetailSavedState.mark(outState, applicationInfo.sourceDir, fallbackSource())
    outState.putParcelable(STATE_TAB_STATE, DetailSavedState.bounded(currentPage()))
    outState.putParcelable(STATE_MEMBER, selectedMember ?: restoringMember?.selection)
    outState.putBoolean(STATE_REOPEN_BUNDLE, reopenBundleSheet)
    outState.putParcelable(STATE_BUNDLE_PARENT, DetailSavedState.bounded(bundleParentPosition))
    outState.putBoolean(STATE_HARMONY, isHarmonyMode)
  }

  @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
  override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
    if (requestCode != SAVE_ICON_REQUEST && requestCode != COPY_ICON_REQUEST) {
      super.onActivityResult(requestCode, resultCode, data)
      return
    }
    val source = data?.data ?: return
    val name = source.lastPathSegment ?: return
    if (requestCode == COPY_ICON_REQUEST) {
      copyToClipboard(ClipData.newUri(contentResolver, name, source))
      return
    }
    pendingIcon = source
    try {
      saveIconDocument.launch(name)
    } catch (error: Exception) {
      pendingIcon = null
      reportIconFailure(error)
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    replaceDetailIntent(intent)
  }

  internal fun replaceDetailIntent(intent: Intent, harmonyMode: Boolean = false, page: DetailPageState? = initialPage(intent)) {
    pendingTabState = page
    isHarmonyMode = harmonyMode
    setIntent(intent)
    viewModel.discardBundleParent()
    clearBundleMember()
    reopenBundleSheet = false
    bundleParentPosition = null
    loadParentDetail()
  }

  internal fun openBundleMember(file: File, owner: AppBundleOwner, sheet: AppBundleSheetPosition? = null, page: DetailPageState? = null) {
    // Keep one detail host and one return target, even when a package links back to another detail page.
    if (isShowingBundleMember || viewModel.loadedPackageSource == null) return
    bundleParentPosition = BundleParentPosition(currentPage(), sheet)
    pendingTabState = page?.copy(source = Uri.fromFile(file).toString())
    viewModel.retainBundleArchiveParent()
    showBundleMember(BundleMemberSelection.from(file, owner))
  }

  private fun showBundleMember(member: BundleMemberSelection) {
    selectedMember = member
    backToBundle.isEnabled = true
    val file = File(member.path)
    binding.collapsedToolbarTitle.resetCollapse()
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
    restoringMember = null
    backToBundle.isEnabled = false
    bundleUpButton?.let {
      binding.toolbar.removeView(it.root)
      bundleUpButton = null
      binding.collapsedToolbarTitle.resetCollapse()
      supportActionBar?.setDisplayHomeAsUpEnabled(true)
      supportActionBar?.setDisplayShowTitleEnabled(true)
      binding.headerLayout.setExpanded(true, false)
    }
  }

  private fun returnToBundle() {
    pendingTabState = bundleParentPosition?.page
    clearBundleMember()
    reopenBundleSheet = true
    loadParentDetail()
  }

  private fun showPendingBundleSheet() {
    if (!reopenBundleSheet || supportFragmentManager.isStateSaved) return
    val source = viewModel.loadedPackageSource ?: return
    reopenBundleSheet = false
    FeaturesDialog.showSplitApksDialog(this, source, bundleParentPosition?.sheet)
    bundleParentPosition = null
  }

  override fun onPostResume() {
    super.onPostResume()
    showPendingBundleSheet()
  }

  override fun onPause() {
    iconShare.cancel()
    super.onPause()
  }

  override fun onResume() {
    super.onResume()
    viewModel.filters.restoreWithCurrentPreferences()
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
    headerController.release()
    super.onDestroy()
  }

  protected fun loadApkFile(uri: Uri, displayName: String? = null) {
    showLoadingDialog()
    viewModel.loadApkAnalysisPackage(requireAvailableCacheDir(), uri, displayName, attaching)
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

  private fun handleFailure(failure: DetailAnalysisState.Failed) {
    dismissLoadingDialog()
    if (failure.target is DetailAnalysisTarget.Installed) {
      onInstalledFailure(failure.reason == DetailAnalysisState.Failure.ARCHIVED)
      return
    }
    showToast(
      when (failure.reason) {
        DetailAnalysisState.Failure.STORAGE -> R.string.toast_not_enough_storage_space
        DetailAnalysisState.Failure.PREVIEW -> R.string.apk_preview_failed
        else -> R.string.toast_use_another_file_manager
      }
    )
    if (isShowingBundleMember) returnToBundle() else finish()
  }

  protected fun onPackageInfoAvailable(packageInfo: PackageInfo, extraBean: DetailExtraBean?, changeMode: Boolean = false) {
    val reuse = viewModel.rendered && !changeMode
    val showHarmony = isHarmonyMode && !isShowingBundleMember
    tabController.reset()
    featureListController.reset()
    toolbarController.reset()
    val saved = pendingTabState?.takeIf { it.source == viewModel.requestedPackageSource }
    pendingTabState = null
    if (!reuse) {
      viewModel.reset(
        restored = saved?.filters,
        abi = saved?.abi,
        navigation = saved?.navigation ?: DetailTabNavigation()
      )
      saved?.let { viewModel.tabs.anchors.putAll(it.anchors) }
    }
    val uiGeneration = viewModel.tabs.session
    menuController.syncQuery()
    val apkPreviewInfo = viewModel.apkPreviewInfo

    stateObserverController.bindFeatures()
    if (!reuse) {
      if (apkPreviewInfo != null) {
        viewModel.initAbiInfo(apkPreviewInfo)
      } else {
        viewModel.initAbiInfo(packageInfo, apkAnalyticsMode)
      }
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
      onlineRuleAnalysisVisible = viewModel.onlineStatisticRulesAvailable.value,
      showHarmonyToggle = extraBean?.variant == Constants.VARIANT_HAP,
      onHarmonyToggle = {
        isHarmonyMode = !isHarmonyMode
        onPackageInfoAvailable(packageInfo, extraBean, changeMode = true)
      }
    )
    if (apkAnalyticsMode && !viewModel.isApkPreview && !isShowingBundleMember) {
      packageComparisonController.setupIfAvailable(packageName, uiGeneration)
    }

    packageContentController.bind(
      packageInfo = packageInfo,
      packageName = packageName,
      isHarmonyMode = showHarmony,
      uiGeneration = uiGeneration,
      reuse = reuse
    )
    restoreMemberFromParent(packageInfo)
    showPendingBundleSheet()
  }

  private fun restoreMemberFromParent(parent: PackageInfo) {
    val pending = restoringMember ?: return
    restoringMember = null
    val file = parent.bundleMemberFile(File(pending.selection.path).name)
    val owner = appBundleOwner
    if (file == null || owner == null) {
      reopenBundleSheet = bundleParentPosition?.sheet != null
      if (!reopenBundleSheet) bundleParentPosition = null
      return
    }
    pendingTabState = pending.page?.copy(source = Uri.fromFile(file).toString())
    viewModel.retainBundleArchiveParent()
    showBundleMember(BundleMemberSelection.from(file, owner))
  }

  private fun updateToolbarCollapse(fraction: Float) {
    val button = bundleUpButton
    if (button == null) binding.collapsedToolbarTitle.updateCollapseFraction(fraction) else button.bundleUpLabels.setCollapseFraction(fraction)
  }

  private fun showAppInfoDialog(packageName: String) {
    if (!viewModel.isPackageInfoAvailable() || viewModel.packageName() != packageName) return
    val tag = AppInfoBottomSheetDialogFragment::class.java.name
    if (supportFragmentManager.findFragmentByTag(tag) != null) return
    AppInfoBottomSheetDialogFragment()
      .putArguments(EXTRA_PACKAGE_NAME to packageName)
      .show(supportFragmentManager, tag)
  }

  internal fun collapseAppBar() {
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
    const val STATE_TAB_STATE = "detail_page_v2"
    const val STATE_MEMBER = "detail_bundle_member"
    const val STATE_REOPEN_BUNDLE = "detail_reopen_bundle"
    const val STATE_BUNDLE_PARENT = "detail_bundle_parent_v2"
    const val STATE_HARMONY = "detail_harmony_mode"
  }
}

@Parcelize
internal data class DetailPageState(
  val source: String,
  val navigation: DetailTabNavigation,
  val abi: String? = null,
  val filters: DetailFilterState? = null,
  val anchors: Map<Int, DetailScrollAnchor> = emptyMap()
) : Parcelable

@Parcelize
internal data class BundleParentPosition(val page: DetailPageState?, val sheet: AppBundleSheetPosition?) : Parcelable

internal fun PackageInfo.bundleMemberFile(name: String?): File? {
  val app = applicationInfo ?: return null
  val paths = listOfNotNull(app.sourceDir) + app.splitSourceDirs.orEmpty()
  return paths.singleOrNull { it.substringAfterLast('/') == name }?.let(::File)
}
