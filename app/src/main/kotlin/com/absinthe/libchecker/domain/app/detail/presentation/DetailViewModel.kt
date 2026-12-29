package com.absinthe.libchecker.domain.app.detail.presentation

import android.content.pm.PackageInfo
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.absinthe.libchecker.annotation.LibType
import com.absinthe.libchecker.constant.options.withOption
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.detail.abi.AppDetailAbiLabelData
import com.absinthe.libchecker.domain.app.detail.action.AppElfDetail
import com.absinthe.libchecker.domain.app.detail.action.DetailItemDialogRequest
import com.absinthe.libchecker.domain.app.detail.action.DetailItemLongClickActions
import com.absinthe.libchecker.domain.app.detail.feature.AppDetailFeatureItemData
import com.absinthe.libchecker.domain.app.detail.header.AppDetailHeaderExtraInfo
import com.absinthe.libchecker.domain.app.detail.header.ArchiveHeaderIdentity
import com.absinthe.libchecker.domain.app.detail.model.AppBundleDisplayData
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceBottomSheetDisplay
import com.absinthe.libchecker.domain.app.detail.model.AppInstallSourceRequesterAccess
import com.absinthe.libchecker.domain.app.detail.model.AppPropItem
import com.absinthe.libchecker.domain.app.detail.model.ComponentDemo
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.app.detail.model.buildComponentMenuState
import com.absinthe.libchecker.domain.app.detail.model.loadComponentDemo
import com.absinthe.libchecker.domain.app.detail.navigation.DetailTabNavigation
import com.absinthe.libchecker.domain.app.detail.packageinfo.GetAppDetailPackageUseCase
import com.absinthe.libchecker.domain.app.detail.presentation.content.DetailContentLoader
import com.absinthe.libchecker.domain.app.detail.statistics.AnalyzeAppStatisticRulesUseCase
import com.absinthe.libchecker.domain.app.detail.statistics.AppStatisticAnalysisState
import com.absinthe.libchecker.domain.app.model.VersionedFeature
import com.absinthe.libchecker.domain.app.packageinfo.ArchivePackage
import com.absinthe.libchecker.domain.app.packageinfo.PrepareApkAnalysisPackageUseCase
import com.absinthe.libchecker.domain.app.packageinfo.releaseApkAnalysisCache
import com.absinthe.libchecker.domain.app.packageinfo.retainApkAnalysisCache
import com.absinthe.libchecker.domain.app.repository.AppListSettingsRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.domain.rules.RuleSettingsRepository
import com.absinthe.libchecker.domain.rules.ruleChanges
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.utils.apk.ApkPreviewInfo
import com.absinthe.libchecker.utils.apk.locale.PackagedLanguageCoverage
import com.absinthe.libchecker.utils.apk.locale.PackagedLanguageScanner
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.extensions.sha256
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

class DetailViewModel(
  private val detailActionLoader: DetailActionLoader,
  detailContentLoader: DetailContentLoader,
  override val filters: DetailFilterController,
  private val detailPresentationLoader: DetailPresentationLoader,
  private val detailPackageLoader: DetailPackageLoader,
  private val appListSettingsRepository: AppListSettingsRepository,
  private val analyzeAppStatisticRules: AnalyzeAppStatisticRulesUseCase,
  ruleSettings: RuleSettingsRepository,
  ruleCatalog: RuleCatalog
) : ViewModel(),
  DetailSessionAccess,
  DetailScreenState,
  DetailDialogActions {
  val itemDisplayOptions = appListSettingsRepository.itemDisplayOptionsValues

  internal val componentDemo = ruleSettings.ruleChanges.distinctUntilChanged().map {
    runCatching { loadComponentDemo(ruleCatalog) }.getOrElseRecoverable {
      Timber.w(it)
      ComponentDemo.Empty
    }
  }

  fun getComponentMenuState(demo: ComponentDemo) = buildComponentMenuState(
    demo = demo,
    options = appListSettingsRepository.itemDisplayOptions,
    colorfulRuleIcon = appListSettingsRepository.colorfulRuleIcon
  )

  fun setComponentDisplayOption(option: Int, checked: Boolean) {
    val options = appListSettingsRepository.itemDisplayOptions.withOption(option, checked)
    appListSettingsRepository.setItemDisplayOptions(options)
  }

  internal val contentState get() = tabs.content

  private var session = DetailAnalysisSession(viewModelScope, 0, null)
  override val featureState get() = session.featureState
  override val tabs = DetailTabsStateHolder(session, detailContentLoader, filters, ruleSettings)
  private val analysis = MutableStateFlow<DetailAnalysisState>(DetailAnalysisState.Idle)
  internal val analysisState = analysis.asStateFlow()
  internal val rendered get() = session.rendered

  internal fun canReattach(source: String) = !session.refreshRequired && requestedPackageSource == source

  internal fun invalidateSource() {
    session.refreshRequired = true
  }

  private val _appInstallSourceDetailsResults = MutableSharedFlow<AppInstallSourceDetailsResult>()
  val appInstallSourceDetailsResults: SharedFlow<AppInstallSourceDetailsResult> =
    _appInstallSourceDetailsResults.asSharedFlow()
  internal val packageOperations = DetailOperationState(viewModelScope, detailActionLoader)
  private val _elfDetailResults = MutableSharedFlow<ElfDetailResult>()
  val elfDetailResults: SharedFlow<ElfDetailResult> = _elfDetailResults.asSharedFlow()
  private val _appStatisticAnalysisState = MutableStateFlow<AppStatisticAnalysisState>(
    AppStatisticAnalysisState.Idle
  )
  val appStatisticAnalysisState: StateFlow<AppStatisticAnalysisState> =
    _appStatisticAnalysisState.asStateFlow()
  private val _onlineStatisticRulesAvailable = MutableStateFlow(false)
  override val onlineStatisticRulesAvailable: StateFlow<Boolean> =
    _onlineStatisticRulesAvailable.asStateFlow()
  private var bundleArchiveParent: BundleArchiveParent? = null
  internal val apkAnalysisPath: String? get() = session.archiveFile?.path
  private var onlineStatisticRulesAvailabilityJob: Job? = null
  private val packageState: DetailPackageState
    get() = session.packageState

  val isApk: Boolean
    get() = packageState.isApk

  val isApkPreview: Boolean
    get() = packageState.isApkPreview

  val packageInfo: PackageInfo
    get() = packageState.packageInfo

  val apkPreviewInfo: ApkPreviewInfo?
    get() = packageState.apkPreviewInfo

  // Dialog collectors stay attached across analysis replacements.
  private val displayedPackage = MutableStateFlow<PackageInfo?>(null)
  override val packageInfoStateFlow = displayedPackage.asStateFlow()
  internal val requestedPackageSource get() = session.target?.source

  internal val loadedPackageSource: String?
    get() = requestedPackageSource.takeIf { packageInfoStateFlow.value != null }

  override val analysisId get() = session.id
  override val isInstalledTarget get() = session.target is DetailAnalysisTarget.Installed

  private fun beginPackageLoad(next: DetailAnalysisTarget, archiveDisplayName: String? = null): Long {
    val previous = session
    session = DetailAnalysisSession(viewModelScope, previous.id + 1, next, archiveDisplayName)
    displayedPackage.value = null
    previous.close()
    packageOperations.cancelPreparation()
    _appStatisticAnalysisState.value = AppStatisticAnalysisState.Idle
    tabs.startAnalysis(session)
    analysis.value = DetailAnalysisState.Loading(next)
    return analysisId
  }

  fun packageName(): String = packageState.packageName()

  internal fun initPackageInfo(pi: PackageInfo) {
    packageState.packageInfo = pi
    displayedPackage.value = pi
  }

  fun isPackageInfoAvailable(): Boolean {
    return packageState.hasPackageInfo()
  }

  private fun ready(target: DetailAnalysisTarget, info: PackageInfo) {
    initPackageInfo(info)
    analysis.value = DetailAnalysisState.Ready(target, info)
  }

  fun loadAppDetailPackage(packageName: String, attach: Boolean = false) {
    val next = DetailAnalysisTarget.Installed(packageName)
    if (attach && !session.refreshRequired && session.target == next) return
    val id = beginPackageLoad(next)
    // A fast PM miss can complete inline on Main.immediate and finish the host
    // before a later request in the same callback replaces this session.
    session.scope.launch(Dispatchers.Main) {
      val result = detailPackageLoader.loadAppDetailPackage(packageName)
      ensureActive()
      if (analysisId != id) return@launch
      publishInstalled(next, result)
    }
  }

  // Owned by the visible host. The session guards the read against a concurrent
  // target switch, including A -> B -> A, without retaining the Activity.
  internal suspend fun refreshInstallation(beforeReload: () -> Unit) {
    val owner = session
    val target = owner.target as? DetailAnalysisTarget.Installed ?: return
    val loaded = analysisState.first { owner !== session || it !is DetailAnalysisState.Loading }
    if (owner !== session || loaded !is DetailAnalysisState.Ready) return
    val result = owner.read { detailPackageLoader.replacementFor(loaded.info) } ?: return
    if (owner !== session || analysisState.value !== loaded) return
    beforeReload()
    beginPackageLoad(target)
    publishInstalled(target, result)
  }

  private fun publishInstalled(target: DetailAnalysisTarget.Installed, result: GetAppDetailPackageUseCase.Result) {
    when (result) {
      is GetAppDetailPackageUseCase.Result.Available -> ready(target, result.packageInfo)
      GetAppDetailPackageUseCase.Result.Archived -> analysis.value = DetailAnalysisState.Failed(target, DetailAnalysisState.Failure.ARCHIVED)
      GetAppDetailPackageUseCase.Result.NotFound -> analysis.value = DetailAnalysisState.Failed(target, DetailAnalysisState.Failure.NOT_FOUND)
    }
  }

  fun loadApkAnalysisPackage(cacheDir: File, uri: Uri, displayName: String? = null, attach: Boolean = false) {
    val source = uri.toString()
    val next = DetailAnalysisTarget.Archive(source)
    if (attach && !session.refreshRequired && session.target == next) {
      val file = session.archiveFile ?: return
      val ready = analysis.value as? DetailAnalysisState.Ready ?: return
      val info = ready.info
      // Defer consumption of the restored page until the prepared files are validated.
      analysis.value = DetailAnalysisState.Loading(next)
      session.scope.launch {
        val valid = withContext(Dispatchers.IO) {
          val app = info.applicationInfo
          file.isFile && app?.sourceDir?.let { File(it).isFile } == true &&
            app.splitSourceDirs.orEmpty().all { File(it).isFile }
        }
        if (!isActive || info !== packageInfoStateFlow.value) return@launch
        if (valid) {
          analysis.value = ready
        } else {
          retainBundleArchiveParent()
          loadApkAnalysisPackage(cacheDir, uri, displayName)
        }
      }
      return
    }
    val parent = bundleArchiveParent?.takeIf { it.source == source }
    val id = beginPackageLoad(next, parent?.displayName ?: displayName)
    // Both copying a member and reparsing a retained parent can outlive navigation.
    val parentRead = bundleArchiveParent?.prepared?.file?.retainApkAnalysisCache()
    session.scope.launch {
      val result = detailPackageLoader.prepareApkAnalysisPackage(cacheDir, uri, parent?.prepared)
      if (!isActive || id != analysisId) {
        if (result.file != parent?.prepared?.file) result.file?.releaseApkAnalysisCache()
        return@launch
      }
      val reusedParent = parent != null && result.file == parent.prepared.file
      if (parent != null) {
        bundleArchiveParent = null
        if (!reusedParent) parent.prepared.file.releaseApkAnalysisCache()
      }
      // Take ownership before the next suspension, even if no Activity is collecting.
      session.ownArchive(result.file)
      if (result is PrepareApkAnalysisPackageUseCase.Result.Available) {
        val identity = parent?.identity?.takeIf { reusedParent } ?: detailPresentationLoader.loadArchiveIdentity(result.packageInfo, result.archive.source)
        ensureActive()
        packageState.source = result.archive.source
        packageState.unresolvedComponentFlags = result.archive.unresolvedFlags
        packageState.archiveIdentity = identity
        ready(next, result.packageInfo)
      } else {
        val reason = if (result == PrepareApkAnalysisPackageUseCase.Result.NotEnoughStorage) {
          DetailAnalysisState.Failure.STORAGE
        } else {
          DetailAnalysisState.Failure.UNREADABLE
        }
        analysis.value = DetailAnalysisState.Failed(next, reason)
      }
    }.invokeOnCompletion { parentRead?.close() }
  }

  override fun onCleared() {
    packageOperations.close()
    session.close()
    discardBundleParent()
    super.onCleared()
  }

  override suspend fun <T> readPackage(info: PackageInfo, read: suspend () -> T): T {
    if (info !== packageInfoStateFlow.value) throw CancellationException("Detail changed")
    return session.read(read)
  }

  private data class BundleArchiveParent(
    val source: String,
    val prepared: PrepareApkAnalysisPackageUseCase.Result.Available,
    val identity: ArchiveHeaderIdentity?,
    val displayName: String?
  )

  internal fun retainBundleArchiveParent() {
    if (!isApk || bundleArchiveParent != null) return
    val info = packageInfoStateFlow.value ?: return
    val source = loadedPackageSource ?: return
    val file = session.detachArchive() ?: return
    bundleArchiveParent = BundleArchiveParent(
      source = source,
      prepared = PrepareApkAnalysisPackageUseCase.Result.Available(file, ArchivePackage(info, packageState.unresolvedComponentFlags, packageState.analysisSource() as AnalysisSource.Archive)),
      identity = packageState.archiveIdentity,
      displayName = packageState.archiveDisplayName
    )
  }

  internal fun discardBundleParent() {
    bundleArchiveParent?.prepared?.file?.releaseApkAnalysisCache()
    bundleArchiveParent = null
  }

  fun loadApkPreview(url: String, attach: Boolean = false) {
    val next = DetailAnalysisTarget.Preview("preview:${url.toByteArray().sha256()}")
    if (attach && !session.refreshRequired && session.target == next) return
    val id = beginPackageLoad(next)
    session.scope.launch {
      val result = detailPackageLoader.getApkPreviewInfo(url)
      ensureActive()
      if (analysisId != id) return@launch
      val preview = result.getOrNull()
      if (preview == null) {
        analysis.value = DetailAnalysisState.Failed(next, DetailAnalysisState.Failure.PREVIEW)
      } else {
        packageState.apkPreviewInfo = preview
        // Legacy detail widgets require a PackageInfo even for metadata-only previews.
        ready(next, PackageInfo())
      }
    }
  }

  fun loadAppInstallSourceDetails(
    packageName: String,
    requesterAccess: AppInstallSourceRequesterAccess
  ) {
    val id = analysisId
    session.installSource?.cancel()
    session.installSource = session.scope.launch {
      _appInstallSourceDetailsResults.emit(
        AppInstallSourceDetailsResult(
          analysisId = id,
          packageName = packageName,
          display = detailActionLoader.getAppInstallSourceBottomSheetDisplay(
            packageName,
            requesterAccess
          )
        )
      )
    }
  }

  data class AppInstallSourceDetailsResult(
    val analysisId: Long,
    val packageName: String,
    val display: AppInstallSourceBottomSheetDisplay?
  )

  override fun extractNativeLibrary(item: LibStringItem): Boolean {
    val info = packageInfoStateFlow.value ?: return false
    return packageOperations.extract(info, isApkPreview, item, session.archiveFile?.retainApkAnalysisCache())
  }

  fun loadElfDetail(packageName: String, elfPath: String, apkName: String?) {
    val id = analysisId
    session.elf?.cancel()
    session.elf = session.scope.launch {
      // A restored sheet can start before its archive has finished loading.
      val loaded = analysisState.first { it !is DetailAnalysisState.Loading }
      if (loaded !is DetailAnalysisState.Ready || loaded.info.packageName != packageName) return@launch
      val source = packageState.analysisSource()
      _elfDetailResults.emit(
        ElfDetailResult(
          analysisId = id,
          packageName = packageName,
          elfPath = elfPath,
          apkName = apkName,
          result = runCatching {
            detailActionLoader.getElfDetail(source, elfPath, apkName)
          }.onFailure { if (it is CancellationException) throw it }
        )
      )
    }
  }

  data class ElfDetailResult(
    val analysisId: Long,
    val packageName: String,
    val elfPath: String,
    val apkName: String?,
    val result: Result<AppElfDetail?>
  )

  fun analyzeOnlineStatistics() {
    if (!isPackageInfoAvailable()) return
    session.statistics?.cancel()
    _appStatisticAnalysisState.value = AppStatisticAnalysisState.Loading(0)
    val source = packageState.analysisSource()
    session.statistics = session.scope.launch {
      val request = this
      val result = runCatching {
        val analyses = withContext(Dispatchers.IO) {
          analyzeAppStatisticRules(source) { progress ->
            request.launch {
              if (_appStatisticAnalysisState.value is AppStatisticAnalysisState.Loading) {
                _appStatisticAnalysisState.value = AppStatisticAnalysisState.Loading(progress.coerceIn(0, 100))
              }
            }
          }
        }
        if (analyses.isEmpty()) AppStatisticAnalysisState.Empty else AppStatisticAnalysisState.Results(analyses)
      }.getOrElse { error ->
        if (error is CancellationException) throw error
        ensureActive()
        Timber.e(error, "Unable to analyze online statistic rules")
        AppStatisticAnalysisState.Error
      }
      ensureActive()
      _appStatisticAnalysisState.value = result
    }
  }

  fun refreshOnlineStatisticRulesAvailability() {
    onlineStatisticRulesAvailabilityJob?.cancel()
    onlineStatisticRulesAvailabilityJob = viewModelScope.launch {
      _onlineStatisticRulesAvailable.value = runCatching {
        withContext(Dispatchers.IO) { analyzeAppStatisticRules.hasSelectedRules() }
      }.getOrElse { error ->
        if (error is CancellationException) throw error
        Timber.e(error, "Unable to check online statistic rule availability")
        false
      }
    }
  }

  fun cancelOnlineStatisticAnalysis() {
    session.statistics?.cancel()
    session.statistics = null
    if (_appStatisticAnalysisState.value is AppStatisticAnalysisState.Loading) {
      _appStatisticAnalysisState.value = AppStatisticAnalysisState.Idle
    }
  }

  fun buildAppDetailAbiLabelData(
    abi: Int,
    abiSet: Collection<Int>,
    apkAnalyticsMode: Boolean
  ): AppDetailAbiLabelData {
    return detailPresentationLoader.buildAppDetailAbiLabelData(abi, abiSet, apkAnalyticsMode)
  }

  suspend fun buildAppDetailHeaderExtraInfo(
    packageInfo: PackageInfo,
    showAndroidVersion: Boolean
  ): AppDetailHeaderExtraInfo {
    return readPackage(packageInfo) { detailPresentationLoader.buildAppDetailHeaderExtraInfo(packageState, packageInfo, showAndroidVersion) }
  }

  fun buildAppDetailHeaderTitleData(
    packageInfo: PackageInfo,
    apkAnalyticsMode: Boolean
  ) = detailPresentationLoader.buildAppDetailHeaderTitleData(packageState, packageInfo, apkAnalyticsMode)

  fun buildAppDetailFeatureItem(
    feature: VersionedFeature,
    currentFeatureCount: Int,
    apkAnalyticsMode: Boolean,
    canShowInstallSource: Boolean,
    canShowAppIcons: Boolean
  ): AppDetailFeatureItemData? {
    return detailPresentationLoader.buildAppDetailFeatureItem(
      featureState = featureState,
      feature = feature,
      currentFeatureCount = currentFeatureCount,
      apkAnalyticsMode = apkAnalyticsMode,
      canShowInstallSource = canShowInstallSource,
      canShowAppIcons = canShowAppIcons
    )
  }

  suspend fun getAppBundleItems(packageInfo: PackageInfo): AppBundleDisplayData {
    return readPackage(packageInfo) { detailActionLoader.getAppBundleItems(packageInfo, packageState) }
  }

  suspend fun getAppInfoBottomSheetState(packageName: String?) = detailActionLoader.getAppInfoBottomSheetState(packageName)

  suspend fun getAppInfoPrimaryActions(packageName: String?) = detailActionLoader.getAppInfoPrimaryActions(packageName)

  suspend fun getAppLaunchAction(packageName: String?) = detailActionLoader.getAppLaunchAction(packageName)

  suspend fun getAlternativeLaunchItems(packageName: String) = detailActionLoader.getAlternativeLaunchItems(packageName)

  suspend fun getXposedInfoBottomSheetDisplay(packageInfo: PackageInfo) = if (isApkPreview || packageInfo.applicationInfo == null) {
    null
  } else {
    readPackage(packageInfo) {
      detailActionLoader.getXposedInfoBottomSheetDisplay(packageInfo, isApk)
    }
  }

  suspend fun getAppManifestProperties(packageInfo: PackageInfo): List<AppPropItem> {
    val properties = apkPreviewInfo?.appProps
    return readPackage(packageInfo) { detailActionLoader.getAppManifestProperties(packageInfo.takeIf { properties == null }, properties) }
  }

  suspend fun isInstalledAppComparisonAvailable(packageName: String): Boolean {
    return detailPackageLoader.isInstalledAppComparisonAvailable(packageName)
  }

  suspend fun loadInstalledAppComparisonPackage(packageName: String): PackageInfo? {
    return detailPackageLoader.loadInstalledAppComparisonPackage(packageName)
  }

  suspend fun buildPackageComparisonSnapshotItem(
    basePackage: PackageInfo,
    analysisPackage: PackageInfo
  ): SnapshotDiffItem {
    return readPackage(analysisPackage) { detailPackageLoader.buildPackageComparisonSnapshotItem(basePackage, packageState.analysisSource() as AnalysisSource.Archive) }
  }

  fun reset(restored: DetailFilterState? = null, abi: String? = null, navigation: DetailTabNavigation = DetailTabNavigation()) {
    if (session.rendered) {
      session.features?.cancel()
      session.abi?.cancel()
      cancelOnlineStatisticAnalysis()
      _appStatisticAnalysisState.value = AppStatisticAnalysisState.Idle
      featureState.reset()
      tabs.reset(restored, abi, navigation)
    } else {
      tabs.restorePage(restored, abi, navigation)
      session.rendered = true
    }
  }

  suspend fun getOverlayDetailBottomSheetResult(item: LCItem) = detailActionLoader.getOverlayDetailBottomSheetResult(item)

  suspend fun getPermissionDetail(permissionName: String) = detailActionLoader.getPermissionDetail(permissionName)

  fun emitFeature(feature: VersionedFeature) {
    session.scope.launch {
      featureState.emitFeature(feature)
    }
  }

  fun setFeatureLoading(loading: Boolean) {
    session.scope.launch {
      featureState.setLoading(loading)
    }
  }

  fun buildSignatureDetailItems(detail: String) = detailActionLoader.buildSignatureDetailItems(detail)

  fun buildDetailItemDialogRequest(
    item: LibStringItemChip,
    @LibType detailType: Int
  ): DetailItemDialogRequest {
    return detailActionLoader.buildDetailItemDialogRequest(item, detailType)
  }

  override fun buildDetailItemLongClickActions(
    item: LibStringItemChip,
    packageName: String,
    @LibType detailType: Int
  ): DetailItemLongClickActions {
    return detailActionLoader.buildDetailItemLongClickActions(
      item = item,
      packageName = packageName,
      detailType = detailType,
      isApk = isApk,
      isApkPreview = isApkPreview
    )
  }

  fun initFeatures(packageInfo: PackageInfo) {
    if (packageInfo !== packageInfoStateFlow.value) return
    session.features?.cancel()
    session.features = detailPresentationLoader.initFeatures(session.scope, featureState, packageState.analysisSource())
  }

  internal fun bundledFontsFor(packageInfo: PackageInfo) = if (isApkPreview) flowOf(emptyList()) else featureState.bundledFontsFor(packageInfo)

  internal suspend fun loadLanguageResources(packageInfo: PackageInfo): PackagedLanguageCoverage {
    val archive = isApk
    return readPackage(packageInfo) {
      withContext(Dispatchers.IO) {
        PackagedLanguageScanner.scan(packageInfo, archive) { ensureActive() }
      }
    }
  }

  fun initAbiInfo(packageInfo: PackageInfo, apkAnalyticsMode: Boolean) {
    if (packageInfo !== packageInfoStateFlow.value) return
    session.abi?.cancel()
    session.abi = detailPresentationLoader.initAbiInfo(session.scope, featureState, packageInfo, apkAnalyticsMode, packageState.analysisSource() as? AnalysisSource.Archive)
  }

  fun initAbiInfo(apkPreviewInfo: ApkPreviewInfo) {
    if (apkPreviewInfo !== this.apkPreviewInfo) return
    session.abi?.cancel()
    session.abi = detailPresentationLoader.initAbiInfo(session.scope, featureState, apkPreviewInfo)
  }

  fun buildProcessFilterData(
    @LibType type: Int,
    permissionNotGrantedLabel: String,
    permissionNotGrantedColor: Int
  ) = filters.buildProcessFilterData(
    type = type,
    componentProcessesMap = contentState.processesMap.value,
    hasDeniedPermissions = tabs.state.value.hasDeniedPermissions,
    permissionNotGrantedLabel = permissionNotGrantedLabel,
    permissionNotGrantedColor = permissionNotGrantedColor
  )
}
