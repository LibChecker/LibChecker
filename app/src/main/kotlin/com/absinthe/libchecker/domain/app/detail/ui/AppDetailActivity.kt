package com.absinthe.libchecker.domain.app.detail.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Parcelable
import androidx.activity.OnBackPressedCallback
import androidx.core.os.BundleCompat
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.ALL
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.compat.IntentCompat
import com.absinthe.libchecker.domain.app.detail.model.DetailExtraBean
import com.absinthe.libchecker.domain.app.detail.navigation.DetailReferenceNavigation
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_DETAIL_BEAN
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_REFERENCE_ORIGIN
import com.absinthe.libchecker.domain.app.detail.packageinfo.GetAppDetailPackageUseCase
import com.absinthe.libchecker.domain.app.detail.presentation.DetailViewModel.PackageLoadResult
import com.absinthe.libchecker.domain.home.presentation.RecentVisitsViewModel
import com.absinthe.libchecker.domain.home.recent.RecentVisit
import com.absinthe.libchecker.domain.statistics.reference.ui.EXTRA_REF_NAME
import com.absinthe.libchecker.domain.statistics.reference.ui.EXTRA_REF_TYPE
import com.absinthe.libchecker.utils.Toasty
import java.io.File
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import org.koin.androidx.viewmodel.ext.android.viewModel
import timber.log.Timber

class AppDetailActivity :
  BaseAppDetailActivity(),
  IDetailContainer {

  private var pkgName: String? = null
  private var refName: String? = null
  private var refType: Int? = null
  private var extraBean: DetailExtraBean? = null
  private val recentVisitsViewModel: RecentVisitsViewModel by viewModel()
  private var recordVisit = true
  private val referenceHistory = ArrayDeque<AppDetailLocation>()
  private var restoring: AppDetailLocation? = null
  internal val referenceOriginPackage: String? get() = intent.detailPackageName()

  override val backToPreviousApp = object : OnBackPressedCallback(false) {
    override fun handleOnBackPressed() {
      val previous = referenceHistory.removeLast()
      isEnabled = referenceHistory.isNotEmpty()
      restoring = previous
      recordVisit = false
      replaceDetailIntent(previous.toIntent(this@AppDetailActivity), previous.harmonyMode)
    }
  }

  override val apkAnalyticsMode: Boolean get() = isShowingBundleMember
  override fun requirePackageName() = if (isShowingBundleMember) loadedApkPath else pkgName
  override fun getToolbar() = binding.toolbar

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    recordVisit = savedInstanceState == null
    if (savedInstanceState != null) {
      BundleCompat.getParcelableArrayList(savedInstanceState, STATE_HISTORY, AppDetailLocation::class.java)?.let(referenceHistory::addAll)
      backToPreviousApp.isEnabled = referenceHistory.isNotEmpty()
      restoring = BundleCompat.getParcelable(savedInstanceState, STATE_LOCATION, AppDetailLocation::class.java)
      val location = restoring
      if (location != null && location.packageName != referenceOriginPackage) setIntent(location.toIntent(this))
    }
    lifecycleScope.launch {
      viewModel.packageLoadResults.collect(::handlePackageLoadResult)
    }
    restoreDetail(savedInstanceState)
  }

  override fun onNewIntent(intent: Intent) {
    val current = currentLocation()
    if (current != null && intent.getStringExtra(EXTRA_REFERENCE_ORIGIN) == current.packageName) {
      if (intent.detailPackageName() != current.packageName || current.memberName != null) {
        if (referenceHistory.size == MAX_REFERENCE_HISTORY) referenceHistory.removeFirst()
        referenceHistory.addLast(current)
      }
    } else {
      referenceHistory.clear()
    }
    backToPreviousApp.isEnabled = referenceHistory.isNotEmpty()
    restoring = null
    recordVisit = true
    super.onNewIntent(intent)
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putParcelableArrayList(STATE_HISTORY, ArrayList(referenceHistory))
    outState.putParcelable(STATE_LOCATION, currentLocation())
  }

  private fun currentLocation(): AppDetailLocation? {
    val name = referenceOriginPackage ?: return null
    val selectedTab = if (viewModel.isPackageInfoAvailable()) typeList.getOrNull(binding.viewpager.currentItem) else null
    return AppDetailLocation(
      packageName = name,
      extra = IntentCompat.getParcelableExtra(intent, EXTRA_DETAIL_BEAN),
      memberName = bundleMemberName ?: restoring?.memberName,
      memberParent = bundleParentPosition ?: restoring?.memberParent,
      tab = restoring?.tab ?: selectedTab,
      harmonyMode = isHarmonyMode
    )
  }

  override fun onPostPackageInfoAvailable() {
    val location = restoring
    if (location == null) {
      if (!isShowingBundleMember) resolveReferenceExtras()
      return
    }
    if (!viewModel.isPackageInfoAvailable() || viewModel.packageInfo.packageName != location.packageName) return
    if (location.memberName != null && !isShowingBundleMember) {
      // Resolve the filename against the current installation in case an update moved the APKs.
      restoring = location.copy(memberName = null)
      val info = viewModel.packageInfo.applicationInfo
      val paths = listOfNotNull(info?.sourceDir) + info?.splitSourceDirs.orEmpty()
      val path = paths.firstOrNull { it.substringAfterLast('/') == location.memberName }
      val owner = appBundleOwner
      if (path != null && owner != null) {
        openBundleMember(File(path), owner, parent = location.memberParent ?: BundleParentPosition(null, null))
        return
      }
    }
    val position = typeList.indexOf(location.tab)
    if (position >= 0) binding.viewpager.setCurrentItem(position, false)
    if (position >= 0 || location.tab != STATIC || staticTabsResolved) restoring = null
    if (location.tab == null && !isShowingBundleMember) resolveReferenceExtras()
  }

  override fun onStaticTabsResolved() {
    if (restoring?.tab == STATIC && restoring?.memberName == null) onPostPackageInfoAvailable()
  }

  override fun onStart() {
    super.onStart()
    registerPackageBroadcast()
  }

  override fun onStop() {
    super.onStop()
    unregisterReceiver(requestPackageReceiver)
  }

  override fun loadParentDetail() {
    isPackageReady = true
    pkgName = referenceOriginPackage
    refName = intent.getStringExtra(EXTRA_REF_NAME)
    refType = intent.getIntExtra(EXTRA_REF_TYPE, ALL)
    extraBean = IntentCompat.getParcelableExtra<DetailExtraBean>(intent, EXTRA_DETAIL_BEAN)

    Timber.d("packageName: $pkgName")
    val packageName = pkgName ?: return
    viewModel.loadAppDetailPackage(packageName)
  }

  private fun handlePackageLoadResult(loadResult: PackageLoadResult) {
    if (isShowingBundleMember || loadResult.packageName != pkgName) {
      return
    }

    when (val result = loadResult.result) {
      is GetAppDetailPackageUseCase.Result.Available -> {
        onPackageInfoAvailable(result.packageInfo, extraBean)
        if (recordVisit) {
          recordVisit = false
          recentVisitsViewModel.record(RecentVisit(loadResult.packageName))
        }
      }

      GetAppDetailPackageUseCase.Result.Archived -> {
        recentVisitsViewModel.remove(RecentVisit(loadResult.packageName))
        Timber.w("isArchivedPackage: ${loadResult.packageName}")
        Toasty.showLong(this, R.string.toast_archived_app_detail_unavailable)
        onRequiredPackageUnavailable()
      }

      GetAppDetailPackageUseCase.Result.NotFound -> {
        recentVisitsViewModel.remove(RecentVisit(loadResult.packageName))
        Timber.d("getPackageInfo: ${loadResult.packageName} failed")
        onRequiredPackageUnavailable()
      }
    }
  }

  private fun resolveReferenceExtras() {
    val navigation = viewModel.buildDetailReferenceNavigation(
      packageName = pkgName,
      refName = refName,
      refType = refType ?: ALL,
      visibleTypes = typeList
    ) ?: return

    navigateToReferenceComponentPosition(navigation)
  }

  private fun navigateToReferenceComponentPosition(navigation: DetailReferenceNavigation) {
    binding.viewpager.currentItem = navigation.tabPosition
    binding.tabLayout.post {
      val targetTab = binding.tabLayout.getTabAt(navigation.tabPosition)
      if (targetTab?.isSelected == false) {
        targetTab.select()
      }
    }

    detailFragmentManager.navigateToComponent(navigation.type, navigation.targetName)
  }

  private val requestPackageReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      if (intent.data?.schemeSpecificPart.orEmpty() == pkgName) {
        if (intent.action == Intent.ACTION_PACKAGE_REMOVED) {
          onRequiredPackageUnavailable()
        } else {
          recreate()
        }
      }
    }
  }

  private fun registerPackageBroadcast() {
    val intentFilter = IntentFilter().apply {
      addAction(Intent.ACTION_PACKAGE_REPLACED)
      addAction(Intent.ACTION_PACKAGE_REMOVED)
      addDataScheme("package")
    }

    registerReceiver(requestPackageReceiver, intentFilter)
  }

  private companion object {
    const val MAX_REFERENCE_HISTORY = 32
    const val STATE_HISTORY = "detail_reference_history"
    const val STATE_LOCATION = "detail_reference_location"
  }
}

private fun Intent.detailPackageName(): String? = getStringExtra(EXTRA_PACKAGE_NAME)
  ?: data?.takeIf { it.isHierarchical && it.scheme == "market" && it.host == "details" }?.getQueryParameter("id")

@Parcelize
internal data class AppDetailLocation(
  val packageName: String,
  val extra: DetailExtraBean?,
  val memberName: String?,
  val memberParent: BundleParentPosition?,
  val tab: Int?,
  val harmonyMode: Boolean
) : Parcelable {
  fun toIntent(activity: AppDetailActivity) = Intent(activity, AppDetailActivity::class.java)
    .putExtra(EXTRA_PACKAGE_NAME, packageName)
    .putExtra(EXTRA_DETAIL_BEAN, extra)
}
