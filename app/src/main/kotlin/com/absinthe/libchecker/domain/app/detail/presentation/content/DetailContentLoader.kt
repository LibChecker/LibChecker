package com.absinthe.libchecker.domain.app.detail.presentation.content

import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.detail.content.DetailContentResolver
import com.absinthe.libchecker.domain.app.detail.presentation.DetailContentState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailFeatureState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailLoadJobsState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailPackageState
import com.absinthe.libchecker.domain.app.detail.presentation.MODE_SORT_BY_SIZE
import com.absinthe.libchecker.domain.app.detail.trace.TRACE_DETAIL_NATIVE_INIT_USE_CASE
import com.absinthe.libchecker.domain.app.detail.trace.traceDetailSection
import com.absinthe.libchecker.domain.app.model.VersionedFeature
import com.absinthe.libchecker.domain.app.repository.AppDetailSettingsRepository
import com.absinthe.libchecker.domain.rules.RuleCatalog
import com.absinthe.libchecker.utils.UiUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import timber.log.Timber

class DetailContentLoader(
  private val contentResolver: DetailContentResolver,
  private val appDetailSettingsRepository: AppDetailSettingsRepository,
  private val ruleCatalog: RuleCatalog
) {
  val contentState = DetailContentState(ruleCatalog)
  private val loadJobsState = DetailLoadJobsState { _, error -> Timber.e(error) }
  val failures = loadJobsState.failures

  suspend fun refreshRuleLabels() {
    // Finish loads started under the old preference before replacing their prepared labels.
    loadJobsState.awaitCurrentLoads()
    contentState.refreshRuleLabels()
  }

  internal fun replace(): DetailContentLoader {
    loadJobsState.cancelAll()
    // A cancelled blocking reader can still populate its own resolver cache before returning.
    return DetailContentLoader(contentResolver.fresh(), appDetailSettingsRepository, ruleCatalog)
  }

  fun initSoAnalysisData(
    scope: CoroutineScope,
    featureState: DetailFeatureState,
    packageState: DetailPackageState
  ) {
    val packageInfo = packageState.packageInfo
    val apkPreviewInfo = packageState.apkPreviewInfo
    val isApkPreview = packageState.isApkPreview
    val isApk = packageState.isApk
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.NATIVE_LIBS,
      scope = scope,
      hasData = contentState.nativeLibTabs.value != null || contentState.nativeLibItems.value != null,
      load = {
        val abiBundle = featureState.abiBundleStateFlow.value
          ?: featureState.abiBundleStateFlow.filterNotNull().first()
        traceDetailSection(TRACE_DETAIL_NATIVE_INIT_USE_CASE) {
          contentResolver.getNativeLibraries(
            packageInfo = packageInfo,
            apkPreviewInfo = apkPreviewInfo,
            isApk = isApk,
            isApkPreview = isApkPreview,
            abi = abiBundle.abi
          )
        }
      }
    ) { nativeLibraries ->
      contentState.emitNativeLibTabs(nativeLibraries.itemsByAbi)
      if (nativeLibraries.selectedAbiSupports16KbPageSize) {
        featureState.emitFeature(VersionedFeature(Features.Ext.ELF_PAGE_SIZE_16KB))
      }
    }
  }

  fun loadSoAnalysisData(
    scope: CoroutineScope,
    packageState: DetailPackageState,
    tab: String
  ) {
    val packageInfo = packageState.packageInfo
    val apkPreviewInfo = packageState.apkPreviewInfo
    val source = when {
      packageState.isApkPreview -> AnalysisSource.Preview(packageInfo)
      packageState.isApk -> AnalysisSource.Archive(packageInfo)
      else -> AnalysisSource.Installed(packageInfo)
    }
    val sortBySizeMode = isSortBySizeMode()
    val key = DetailLoadJobsState.Key.NATIVE_CHIPS
    loadJobsState.cancel(key)
    contentState.nativeLibItems.value = contentState.cachedNativeLibItems(tab, sortBySizeMode)
    contentState.nativeLibItemsFor(tab)?.let {
      var complete = true
      loadJobsState.launchIfNeeded(key, scope, contentState.nativeLibItems.value != null, load = {
        contentResolver.buildChipList(
          source = source,
          apkPreviewInfo = apkPreviewInfo,
          tab = tab,
          items = it,
          sortBySize = sortBySizeMode,
          onIncomplete = { complete = false }
        )
      }) { items ->
        if (complete) contentState.cacheNativeLibItems(tab, sortBySizeMode, items)
        contentState.nativeLibItems.emit(items)
      }
    }
  }

  fun probeStatic(scope: CoroutineScope, packageState: DetailPackageState, packageName: String) {
    val packageInfo = packageState.packageInfo
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.STATIC_LIBS,
      scope = scope,
      hasData = contentState.staticLibItems.value != null,
      load = { contentResolver.getStaticLibraryTabItems(packageInfo, packageName, isSortBySizeMode()) },
      publish = contentState.staticLibItems::emit
    )
  }

  fun initMetaDataData(
    scope: CoroutineScope,
    packageState: DetailPackageState
  ) {
    val packageInfo = packageState.packageInfo
    val apkPreviewInfo = packageState.apkPreviewInfo
    val isApkPreview = packageState.isApkPreview
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.METADATA,
      scope = scope,
      hasData = contentState.metaDataItems.value != null,
      load = {
        contentResolver.getMetadataChips(
          packageInfo = packageInfo,
          apkPreviewInfo = apkPreviewInfo,
          isApkPreview = isApkPreview
        )
      },
      publish = contentState.metaDataItems::emit
    )
  }

  fun initPermissionData(
    scope: CoroutineScope,
    featureState: DetailFeatureState,
    packageState: DetailPackageState
  ) {
    val packageInfo = packageState.packageInfo
    val apkPreviewInfo = packageState.apkPreviewInfo
    val isApkPreview = packageState.isApkPreview
    val isApk = packageState.isApk
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.PERMISSIONS,
      scope = scope,
      hasData = contentState.permissionsItems.value != null,
      load = {
        contentResolver.getPermissionChips(
          packageInfo = packageInfo,
          apkPreviewInfo = apkPreviewInfo,
          isApk = isApk,
          isApkPreview = isApkPreview
        )
      }
    ) { permissions ->
      contentState.permissionsItems.emit(permissions.items)
      if (permissions.hasLiveUpdateNotification) {
        featureState.emitFeature(VersionedFeature(Features.LIVE_UPDATE_NOTIFICATION))
      }
    }
  }

  fun initDexData(
    scope: CoroutineScope,
    packageState: DetailPackageState
  ) {
    val packageInfo = packageState.packageInfo
    val sortBySizeMode = isSortBySizeMode()
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.DEX,
      scope = scope,
      hasData = contentState.dexLibItems.value != null,
      load = {
        contentResolver.getDexChips(
          packageInfo = packageInfo,
          sortBySizeMode = sortBySizeMode
        )
      },
      publish = contentState.dexLibItems::emit
    )
  }

  fun initSignatures(
    scope: CoroutineScope,
    packageState: DetailPackageState
  ) {
    val packageInfo = packageState.packageInfo
    val isApk = packageState.isApk
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.SIGNATURES,
      scope = scope,
      hasData = contentState.signatures.value != null,
      load = {
        contentResolver.getSignatureChips(packageInfo, isApk)
      },
      publish = contentState.signatures::emit
    )
  }

  fun initComponentsData(
    scope: CoroutineScope,
    packageState: DetailPackageState
  ) {
    val packageInfo = packageState.packageInfo
    val isApk = packageState.isApk
    val unresolvedComponentFlags = packageState.unresolvedComponentFlags
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.COMPONENTS,
      scope = scope,
      hasData = contentState.hasComponentsData(),
      load = {
        contentResolver.getComponentChips(
          packageInfo,
          isApk,
          unresolvedComponentFlags
        )
      }
    ) { components ->
      contentState.emitComponents(components) { UiUtils.getRandomColor() }
    }
  }

  fun initComponentsDataInPreview(
    scope: CoroutineScope,
    packageState: DetailPackageState
  ) {
    val previewInfo = packageState.apkPreviewInfo ?: return
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.COMPONENTS,
      scope = scope,
      hasData = contentState.hasComponentsData(),
      load = { contentResolver.getComponentChips(previewInfo) },
      publish = contentState::emitComponentItems
    )
  }

  fun initAbilities(
    scope: CoroutineScope,
    packageName: String
  ) {
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.ABILITIES,
      scope = scope,
      hasData = contentState.abilitiesMap.valueAt(0).value != null,
      load = { contentResolver.getAbilityChips(packageName) },
      publish = contentState::emitAbilities
    )
  }

  private fun isSortBySizeMode(): Boolean {
    return appDetailSettingsRepository.sortMode == MODE_SORT_BY_SIZE
  }
}
