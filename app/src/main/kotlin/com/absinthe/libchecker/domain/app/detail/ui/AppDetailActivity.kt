package com.absinthe.libchecker.domain.app.detail.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.os.Bundle
import android.os.Parcelable
import androidx.activity.OnBackPressedCallback
import androidx.core.os.BundleCompat
import androidx.lifecycle.lifecycleScope
import com.absinthe.libchecker.BuildConfig
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.ALL
import com.absinthe.libchecker.domain.app.detail.model.DetailExtraBean
import com.absinthe.libchecker.domain.app.detail.navigation.DetailTabNavigation
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_PACKAGE_NAME
import com.absinthe.libchecker.domain.app.detail.navigation.EXTRA_REFERENCE_ORIGIN
import com.absinthe.libchecker.domain.app.detail.navigation.detailExtra
import com.absinthe.libchecker.domain.app.detail.navigation.putDetailExtra
import com.absinthe.libchecker.domain.home.presentation.RecentVisitsViewModel
import com.absinthe.libchecker.domain.home.recent.RecentVisit
import com.absinthe.libchecker.domain.statistics.reference.ui.EXTRA_REF_NAME
import com.absinthe.libchecker.domain.statistics.reference.ui.EXTRA_REF_TYPE
import com.absinthe.libchecker.utils.Toasty
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import org.koin.androidx.viewmodel.ext.android.viewModel
import timber.log.Timber

class AppDetailActivity : BaseAppDetailActivity() {

  private var pkgName: String? = null
  private var extraBean: DetailExtraBean? = null
  private val recentVisitsViewModel: RecentVisitsViewModel by viewModel()
  private var recordVisit = true
  private var checkOnStart = false
  internal var installationCheck: Job? = null
    private set
  private val referenceHistory = ArrayDeque<AppDetailLocation>()
  private var pendingMember: AppDetailLocation? = null
  internal val referenceOriginPackage: String? get() = intent.detailPackageName()

  override val backToPreviousApp = object : OnBackPressedCallback(false) {
    override fun handleOnBackPressed() {
      val previous = referenceHistory.removeLast()
      isEnabled = referenceHistory.isNotEmpty()
      pendingMember = previous.takeIf { it.memberName != null }
      recordVisit = false
      replaceDetailIntent(previous.toIntent(this@AppDetailActivity), previous.harmonyMode, pendingMember?.memberParent?.page ?: previous.page)
    }
  }

  override val apkAnalyticsMode: Boolean get() = isShowingBundleMember
  override fun requirePackageName() = if (isShowingBundleMember) loadedApkPath else pkgName

  override fun fallbackSource() = referenceOriginPackage

  internal override fun prepareLaunch(fallback: String?): Boolean {
    if (fallback == null) return intent.discardLegacyExtra()
    setIntent(AppDetailLocation(fallback, null).toIntent(this))
    return true
  }

  override fun onDetailCreated(savedInstanceState: Bundle?) {
    recordVisit = savedInstanceState?.getBoolean("detail_record_visit") ?: true
    if (savedInstanceState != null) {
      BundleCompat.getParcelableArrayList(savedInstanceState, STATE_HISTORY, AppDetailLocation::class.java)?.let(referenceHistory::addAll)
      backToPreviousApp.isEnabled = referenceHistory.isNotEmpty()
      val location = BundleCompat.getParcelable(savedInstanceState, STATE_LOCATION, AppDetailLocation::class.java)
      pendingMember = location?.takeIf { it.memberName != null }
      if (location != null && location.packageName != referenceOriginPackage) setIntent(location.toIntent(this))
    }
    pkgName = referenceOriginPackage
  }

  override fun onNewIntent(intent: Intent) {
    if (!intent.discardLegacyExtra()) return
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
    pendingMember = null
    recordVisit = true
    super.onNewIntent(intent)
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putBoolean("detail_record_visit", recordVisit)
    outState.putParcelableArrayList(STATE_HISTORY, DetailSavedState.history(referenceHistory))
    // Base saves the active page and member. Only a member still waiting for its parent needs replay.
    outState.putParcelable(STATE_LOCATION, DetailSavedState.bounded(pendingMember) ?: referenceOriginPackage?.let { AppDetailLocation(it, intent.detailExtra()) })
  }

  private fun currentLocation(): AppDetailLocation? {
    val name = referenceOriginPackage ?: return null
    return pendingMember ?: AppDetailLocation(
      packageName = name,
      extra = intent.detailExtra(),
      memberName = bundleMemberName,
      memberParent = bundleParentPosition,
      page = currentPage(),
      harmonyMode = isHarmonyMode
    )
  }

  private fun reopenMember() {
    val location = pendingMember ?: return
    pendingMember = null
    // An update can move the installation. Only reopen a file still owned by this package.
    val file = viewModel.packageInfo.bundleMemberFile(location.memberName) ?: return
    openBundleMember(file, appBundleOwner ?: return, location.memberParent?.sheet, location.page)
  }

  override fun onStart() {
    super.onStart()
    registerPackageBroadcast()
    if (checkOnStart) checkInstallation()
    checkOnStart = false
  }

  override fun onStop() {
    checkOnStart = true
    installationCheck?.cancel()
    unregisterReceiver(requestPackageReceiver)
    super.onStop()
  }

  override fun loadParentDetail() {
    // The inherited availability check is only for staged files. Installed
    // sessions use a revision-aware probe instead of a synchronous PM lookup.
    isPackageReady = false
    pkgName = referenceOriginPackage
    extraBean = intent.detailExtra()

    Timber.d("packageName: $pkgName")
    val packageName = pkgName ?: return
    if (attaching && viewModel.canReattach(packageName)) checkOnStart = true
    viewModel.loadAppDetailPackage(packageName, attaching)
  }

  override fun onInstalledReady(info: PackageInfo) {
    val name = pkgName ?: return
    onPackageInfoAvailable(info, extraBean)
    if (recordVisit) {
      recordVisit = false
      recentVisitsViewModel.record(RecentVisit(name))
    }
    reopenMember()
  }

  override fun onInstalledFailure(archived: Boolean) {
    pkgName?.let { recentVisitsViewModel.remove(RecentVisit(it)) }
    if (archived) Toasty.showLong(this, R.string.toast_archived_app_detail_unavailable)
    onRequiredPackageUnavailable()
  }

  internal override fun initialPage(intent: Intent): DetailPageState? {
    val source = intent.detailPackageName() ?: return null
    val type = intent.getIntExtra(EXTRA_REF_TYPE, ALL)
    val name = intent.getStringExtra(EXTRA_REF_NAME)
    val navigation = when {
      name != null -> DetailTabNavigation.fromReference(source, type, name)
      BuildConfig.DEBUG && type != ALL -> DetailTabNavigation(selectedType = type)
      else -> return null
    }
    return DetailPageState(source, navigation)
  }

  private fun checkInstallation() {
    if (!viewModel.isInstalledTarget) return
    installationCheck?.cancel()
    installationCheck = lifecycleScope.launch {
      viewModel.refreshInstallation(::prepareInstallationReload)
    }
  }

  internal val requestPackageReceiver: BroadcastReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      if (intent.data?.schemeSpecificPart != pkgName) return
      if (intent.action != Intent.ACTION_PACKAGE_REPLACED && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
        // A pending resume probe can also land between REMOVED and REPLACED.
        installationCheck?.cancel()
        return
      }
      if (isShowingBundleMember) {
        if (intent.action == Intent.ACTION_PACKAGE_REMOVED) return onRequiredPackageUnavailable()
        viewModel.invalidateSource()
        recreate()
      } else {
        checkInstallation()
      }
    }
  }

  private fun registerPackageBroadcast() {
    val intentFilter = IntentFilter().apply {
      addAction(Intent.ACTION_PACKAGE_ADDED)
      addAction(Intent.ACTION_PACKAGE_REPLACED)
      addAction(Intent.ACTION_PACKAGE_REMOVED)
      addDataScheme("package")
    }

    registerReceiver(requestPackageReceiver, intentFilter)
  }

  private companion object {
    const val MAX_REFERENCE_HISTORY = 32
    const val STATE_HISTORY = "detail_reference_history_v2"
    const val STATE_LOCATION = "detail_reference_location_v2"
  }
}

// Android may discard saved state on upgrade but still replay the original task intent.
private fun Intent.discardLegacyExtra(): Boolean {
  return runCatching {
    removeExtra("EXTRA_DETAIL_BEAN")
    true
  }.getOrElse { error ->
    if (error !is RuntimeException) throw error
    // Older releases eagerly unpack the whole Bundle, even when removing one key.
    Timber.w(error, "Ignoring unreadable detail extras")
    replaceExtras(null as Bundle?)
    detailPackageName() != null
  }
}

private fun Intent.detailPackageName(): String? = getStringExtra(EXTRA_PACKAGE_NAME)
  ?: data?.takeIf { it.isHierarchical && it.scheme == "market" && it.host == "details" }?.getQueryParameter("id")

@Parcelize
internal data class AppDetailLocation(
  val packageName: String,
  val extra: DetailExtraBean?,
  val memberName: String? = null,
  val memberParent: BundleParentPosition? = null,
  val page: DetailPageState? = null,
  val harmonyMode: Boolean = false
) : Parcelable {
  fun toIntent(activity: AppDetailActivity) = Intent(activity, AppDetailActivity::class.java)
    .putExtra(EXTRA_PACKAGE_NAME, packageName)
    .putDetailExtra(extra)
}
