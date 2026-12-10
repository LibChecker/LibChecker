package com.absinthe.libchecker.domain.home.ui

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.PointF
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.get
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.databinding.ActivityMainBinding
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.ui.AppDetailActivity
import com.absinthe.libchecker.domain.app.list.presentation.AppListViewModel
import com.absinthe.libchecker.domain.app.sync.AppListSyncCoordinator
import com.absinthe.libchecker.domain.home.model.HomeToolbarTitleState
import com.absinthe.libchecker.domain.home.presentation.HomeDestination
import com.absinthe.libchecker.domain.home.presentation.HomeNavigationState
import com.absinthe.libchecker.domain.home.presentation.HomeViewModel
import com.absinthe.libchecker.domain.home.presentation.RecentVisitsViewModel
import com.absinthe.libchecker.domain.home.ui.view.HomeToolbarTitleView
import com.absinthe.libchecker.domain.home.ui.view.RecentVisitItem
import com.absinthe.libchecker.domain.rules.CloudRulesRepository
import com.absinthe.libchecker.domain.snapshot.backup.ui.SnapshotBackupBottomSheetDialogFragment
import com.absinthe.libchecker.domain.statistics.reference.repository.LibReferenceSettingsRepository
import com.absinthe.libchecker.services.IWorkerService
import com.absinthe.libchecker.services.WorkerService
import com.absinthe.libchecker.ui.base.BaseActivity
import com.absinthe.libchecker.ui.base.IAppBarContainer
import com.absinthe.libchecker.ui.base.ListInsetsHost
import com.absinthe.libchecker.utils.LCAppUtils
import com.absinthe.libchecker.utils.Telemetry
import com.absinthe.libchecker.utils.extensions.addBackStateHandler
import com.absinthe.libchecker.utils.extensions.doOnMainThreadIdle
import com.absinthe.libchecker.utils.extensions.isKeyboardShowing
import com.absinthe.libchecker.utils.extensions.launchDetailPage
import com.absinthe.libchecker.utils.extensions.launchLibReferencePage
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationBarView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import timber.log.Timber

class MainActivity :
  BaseActivity<ActivityMainBinding>(),
  AppListHost,
  StatisticsHost,
  INavViewContainer,
  ListInsetsHost,
  IAppBarContainer {

  private var pendingRestoreUri: Uri? = null
  private val fragmentLifecycleCallbacks =
    object : FragmentManager.FragmentLifecycleCallbacks() {
      override fun onFragmentDetached(fragmentManager: FragmentManager, fragment: Fragment) {
        if (fragment is SnapshotBackupBottomSheetDialogFragment) {
          binding.root.post(::dispatchPendingRestoreUri)
        }
      }
    }

  override fun inflateBinding(inflater: LayoutInflater) = ActivityMainBinding.inflate(inflater)

  private val appListViewModel: AppListViewModel by viewModel()
  private val appSync: AppListSyncCoordinator by viewModel()
  private val referenceSettings: LibReferenceSettingsRepository by inject()
  private val homeViewModel: HomeViewModel by viewModel()
  private val recentVisitsViewModel: RecentVisitsViewModel by viewModel()
  private val appearance by lazy { HomeAppearanceController(binding, appearanceSettings.appearance) }
  private val recentVisits by lazy {
    HomeRecentVisitsController(binding, recentVisitsViewModel, appearance::revealNavigation, ::openRecentVisit)
  }
  internal val recentVisitsPopup get() = recentVisits.popup
  private val cloudRulesRepository: CloudRulesRepository by inject()
  private lateinit var pages: HomePagerController
  private val imeController get() = appearance.imeController
  override val keyboardNavigationOffset: Float get() = imeController?.navigationOffset ?: 0f

  override fun registerHomeListInsets(view: View, owner: LifecycleOwner) {
    imeController?.registerList(view, owner)
  }

  override fun observeKeyboardInsets(owner: LifecycleOwner, frame: (WindowInsetsCompat) -> Unit, end: () -> Unit) {
    imeController?.observe(owner, frame, end)
  }

  private val toolbarTitleView by lazy { HomeToolbarTitleView(this) }
  private lateinit var toolbarTitleState: HomeToolbarTitleState
  private val workerServiceConnection = object : ServiceConnection {
    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
      if (service?.pingBinder() == true) {
        appSync.setFeatureInitializer(IWorkerService.Stub.asInterface(service)::initFeatures)
      }
    }

    override fun onServiceDisconnected(name: ComponentName?) {
      appSync.setFeatureInitializer(null)
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)

    if (intent.getBooleanExtra(Constants.PP_FROM_CLOUD_RULES_UPDATE, false)) {
      Timber.w("Reinitializing updated rule database")
      cloudRulesRepository.reinitializeRules()
    }

    supportFragmentManager.registerFragmentLifecycleCallbacks(fragmentLifecycleCallbacks, false)
    initView()
    initObserver()
    bindService(
      Intent(this, WorkerService::class.java).apply {
        setPackage(packageName)
      },
      workerServiceConnection,
      BIND_AUTO_CREATE
    )
    homeViewModel.clearApkCache()
    if (savedInstanceState == null) {
      handleIntent(intent)
    } else {
      pendingRestoreUri = savedInstanceState.getString("pendingSnapshotRestore")?.let(Uri::parse)
    }
  }

  override fun onPostCreate(savedInstanceState: Bundle?) {
    super.onPostCreate(savedInstanceState)
    // ViewPager restores its selected item with the view hierarchy.
    pages.syncSelection()
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleIntent(intent)
  }

  override fun onSaveInstanceState(outState: Bundle) {
    pendingRestoreUri?.let { outState.putString("pendingSnapshotRestore", it.toString()) }
    super.onSaveInstanceState(outState)
  }

  override fun onResumeFragments() {
    super.onResumeFragments()
    dispatchPendingRestoreUri()
  }

  private fun dispatchPendingRestoreUri() {
    val restoreUri = pendingRestoreUri ?: return
    if (supportFragmentManager.isStateSaved) {
      return
    }
    val tag = SnapshotBackupBottomSheetDialogFragment::class.java.name
    val currentSheet =
      supportFragmentManager.findFragmentByTag(tag) as? SnapshotBackupBottomSheetDialogFragment
    if (currentSheet?.isRemoving == true) {
      return
    }
    if (currentSheet != null) {
      currentSheet.restoreFromLaunchUri(restoreUri)
      pendingRestoreUri = null
    } else if (showBackupBottomSheet(restoreUri)) {
      pendingRestoreUri = null
    }
  }

  private fun showBackupBottomSheet(restoreUri: Uri? = null): Boolean {
    val tag = SnapshotBackupBottomSheetDialogFragment::class.java.name
    if (supportFragmentManager.findFragmentByTag(tag) != null) {
      return false
    }
    return runCatching {
      SnapshotBackupBottomSheetDialogFragment
        .newInstance(restoreUri)
        .showNow(supportFragmentManager, tag)
    }.onFailure(Timber::e).isSuccess
  }

  override fun onDestroy() {
    supportFragmentManager.unregisterFragmentLifecycleCallbacks(fragmentLifecycleCallbacks)
    appSync.setFeatureInitializer(null)
    pages.dispose()
    appearance.dispose()
    recentVisits.dismiss()
    super.onDestroy()
    unbindService(workerServiceConnection)
  }

  override fun onPause() {
    recentVisits.dismiss()
    saveToolbarMenuState()
    super.onPause()
  }

  private fun saveToolbarMenuState() {
    if (!isBindingInitialized()) {
      return
    }
    val searchItem = binding.toolbar.menu?.findItem(R.id.search)
    homeViewModel.saveSearch(binding.toolbar.hasExpandedActionView() && searchItem?.isActionViewExpanded == true)
  }

  override fun showNavigationView() = appearance.showNavigationView()

  override fun hideNavigationView() = appearance.hideNavigationView()

  override fun showProgressBar() {
    Timber.d("showProgressBar")
    binding.progressHorizontal.show()
  }

  override fun hideProgressBar() {
    Timber.d("hideProgressBar")
    binding.progressHorizontal.hide()
  }

  override fun scheduleAppbarLiftingStatus(isLifted: Boolean) = appearance.appBar.updateAppbarContentUnderlap(isLifted)

  override fun setAppbarReturnTopRunning(running: Boolean) = appearance.appBar.setAppbarReturnTopRunning(running)

  override fun setBlurDesignEnabled(enabled: Boolean) = appearance.setBlurDesignEnabled(enabled)

  override fun setFloatingNavBarEnabled(enabled: Boolean) = appearance.navigation.setFloatingNavBarEnabled(enabled)

  override fun appListVisibleBottom(list: View): Int = appearance.appListVisibleBottom(list)

  override fun showAppListLight(color: Int, bottom: Boolean) = appearance.showAppListLight(color, bottom)

  override fun clearAppListLight() = appearance.clearAppListLight()

  override fun setLiftOnScrollTargetView(targetView: View) = appearance.appBar.setLiftOnScrollTargetView(targetView)

  override fun prepareAppbarContentInset(targetView: View) = appearance.appBar.prepareAppbarContentInset(targetView)

  override fun updateStatisticsIcon(treemap: Boolean) {
    (binding.navView as NavigationBarView).menu.findItem(R.id.navigation_classify)
      .setIcon(if (treemap) R.drawable.ic_reference_treemap else R.drawable.ic_reference_list)
  }

  private fun initView() {
    val navView = binding.navView as NavigationBarView
    updateStatisticsIcon(referenceSettings.treemapEnabled)
    setSupportActionBar(binding.toolbar)
    binding.toolbar.isBackInvokedCallbackEnabled = false
    setupToolbarTitle()

    binding.apply {
      (container as ViewGroup).bringChildToFront(binding.appbar)
      pages = HomePagerController(this@MainActivity, binding, appearance, homeViewModel::select)

      navView.apply {
        if (this is BottomNavigationView) {
          appearance.attachBehavior(this)
        }
        requestLayout()
        setOnItemSelectedListener {
          HomeDestination.fromNavigationItemId(it.itemId)?.let { destination ->
            if (destination.pageIndex != viewpager.currentItem && imeController?.miniActive == true) {
              imeController?.hideKeyboard(window)
            }
            pages.tap(destination)
            true
          } ?: false
        }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
      }
    }

    recentVisits.bind(navView, lifecycleScope)

    onBackPressedDispatcher.addBackStateHandler(
      lifecycleOwner = this,
      enabledState = { binding.toolbar.hasExpandedActionView() && !isKeyboardShowing() },
      handler = { binding.toolbar.collapseActionView() }
    )
    appearance.bind(navView)
    lifecycleScope.launch {
      repeatOnLifecycle(Lifecycle.State.STARTED) {
        appearanceSettings.appearanceValues.collectLatest { settings ->
          // Keep the existing in-place toggle animation; cancellation coalesces rapid changes.
          delay(300)
          appearance.applySettings(settings)
        }
      }
    }
  }

  override fun pinListItem(source: View, touch: PointF?, item: RecentVisitItem): Boolean = recentVisits.pinListItem(source, touch, item)

  private fun openRecentVisit(item: RecentVisitItem) {
    val visit = item.visit
    if (visit.type != null) {
      launchLibReferencePage(visit.name, visit.label ?: item.label, visit.type, visit.referredList?.toTypedArray())
    } else if (item.app != null) {
      launchDetailPage(item.app)
    } else {
      startActivity(Intent(this, AppDetailActivity::class.java).putExtra(EXTRA_PACKAGE_NAME, visit.name))
    }
  }

  private fun setupToolbarTitle() {
    supportActionBar?.title = null
    binding.toolbar.title = null
    renderToolbarTitle(HomeToolbarTitleState(title = LCAppUtils.buildAppTitle(this)))
    if (toolbarTitleView.parent == null) {
      binding.toolbar.addView(
        toolbarTitleView,
        Toolbar.LayoutParams(
          ViewGroup.LayoutParams.WRAP_CONTENT,
          ViewGroup.LayoutParams.MATCH_PARENT
        ).apply {
          gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
      )
    }
  }

  private fun renderToolbarTitle(state: HomeToolbarTitleState) {
    toolbarTitleState = state
    toolbarTitleView.bind(
      homeViewModel.navigation.value.subpage?.title?.let { HomeToolbarTitleState(title = getString(it)) } ?: state
    )
  }

  private fun renderNavigation(state: HomeNavigationState) {
    val nav = binding.navView as NavigationBarView
    nav.post { recentVisits.bindRecentVisitsShortcuts(nav) }
    val bottomNav = binding.navView as? BottomNavigationView
    if (bottomNav != null) {
      val show = state.showBottomNavigation
      if (show && !bottomNav.isVisible) appearance.revealNavigation()
      bottomNav.isVisible = show
    }
    supportActionBar?.setDisplayHomeAsUpEnabled(state.subpage != null)
    binding.toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
    if (::toolbarTitleState.isInitialized) renderToolbarTitle(toolbarTitleState)
  }

  override fun onResume() {
    super.onResume()
    recentVisitsViewModel.refresh()
    if (appListViewModel.permissionCheckPending) {
      val granted =
        ContextCompat.checkSelfPermission(
          this,
          Constants.GET_INSTALLED_APPS
        ) == PackageManager.PERMISSION_GRANTED
      if (granted) {
        appListViewModel.permissionCheckPending = false
        appSync.initItems()
      }
    }
  }

  private fun handleIntent(intent: Intent) {
    val destination = if (intent.action == Intent.ACTION_VIEW && intent.data?.scheme == "content") {
      pendingRestoreUri = intent.data
      dispatchPendingRestoreUri()
      HomeDestination.SNAPSHOT
    } else {
      HomeDestination.fromLaunchAction(intent.action)
    }
    destination?.let(pages::selectImmediately)
    Telemetry.recordEvent(
      Constants.Event.LAUNCH_ACTION,
      mapOf(Telemetry.Param.VALUE to intent.action.toString())
    )
  }

  private fun initObserver() {
    homeViewModel.navigation.distinctUntilChanged { old, new ->
      old.destination == new.destination && old.subpage == new.subpage
    }.onEach(::renderNavigation).launchIn(lifecycleScope)
    appSync.apply {
      effect.onEach {
        if (it == AppListSyncCoordinator.Effect.ShowApps) {
          pages.selectImmediately(HomeDestination.APP_LIST)
        }
      }.launchIn(lifecycleScope)

      initializeIfNeeded()
      initProgress.map { it != null }.distinctUntilChanged().onEach { initializing ->
        doOnMainThreadIdle {
          if (initializing) hideNavigationView() else showNavigationView()
        }
      }.launchIn(lifecycleScope)

      toolbarLoading.onEach {
        renderToolbarTitle(toolbarTitleState.withLoading(it))
      }.launchIn(lifecycleScope)
    }
  }
}
