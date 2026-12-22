package com.absinthe.libchecker.domain.app.detail.presentation.content

import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.DEX
import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.domain.app.detail.content.AppDetailComponents
import com.absinthe.libchecker.domain.app.detail.content.DetailContentResolver
import com.absinthe.libchecker.domain.app.detail.model.ComponentSdkDetector
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.app.detail.presentation.DetailContentState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailFeatureState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailLoadJobsState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailPackageState
import com.absinthe.libchecker.domain.app.detail.presentation.MODE_SORT_BY_SIZE
import com.absinthe.libchecker.domain.app.detail.trace.TRACE_DETAIL_NATIVE_INIT_USE_CASE
import com.absinthe.libchecker.domain.app.detail.trace.traceDetailSection
import com.absinthe.libchecker.domain.app.model.VersionedFeature
import com.absinthe.libchecker.domain.app.repository.AppDetailSettingsRepository
import com.absinthe.libchecker.utils.UiUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import timber.log.Timber

class DetailContentLoader(
  private val contentResolver: DetailContentResolver,
  private val appDetailSettingsRepository: AppDetailSettingsRepository
) {
  val contentState = DetailContentState()
  internal val componentGroups = MutableStateFlow<SdkGroupingSource?>(null)
  internal val nativeGroups = MutableStateFlow<SdkGroupingSource?>(null)

  private fun publishNative(items: List<LibStringItemChip>?) {
    nativeGroups.value = items?.let { SdkGroupingSource(contentResolver.ruleCatalog, mapOf(NATIVE to it)) }
    contentState.nativeLibItems.value = items
  }
  private val loadJobsState = DetailLoadJobsState { _, error -> Timber.e(error) }
  val failures = loadJobsState.failures

  internal fun refreshRules(scope: CoroutineScope) {
    contentState.invalidateNativeRules()
    loadJobsState.refreshRules(scope)
  }

  internal fun replace(): DetailContentLoader {
    loadJobsState.cancelAll()
    // A cancelled blocking reader can still populate its own resolver cache before returning.
    return DetailContentLoader(contentResolver.fresh(), appDetailSettingsRepository)
  }

  fun initSoAnalysisData(
    scope: CoroutineScope,
    featureState: DetailFeatureState,
    packageState: DetailPackageState
  ) {
    val source = packageState.analysisSource()
    val apkPreviewInfo = packageState.apkPreviewInfo
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.NATIVE_LIBS,
      scope = scope,
      hasData = contentState.nativeLibraries.value?.complete == true,
      load = {
        val abiBundle = featureState.abiBundleStateFlow.value
          ?: featureState.abiBundleStateFlow.filterNotNull().first()
        traceDetailSection(TRACE_DETAIL_NATIVE_INIT_USE_CASE) {
          contentResolver.getNativeLibraries(
            source = source,
            apkPreviewInfo = apkPreviewInfo,
            abi = abiBundle.abi
          )
        }
      }
    ) { nativeLibraries ->
      if (nativeLibraries != contentState.nativeLibraries.value) {
        loadJobsState.cancel(DetailLoadJobsState.Key.NATIVE_CHIPS)
        contentState.emitNativeLibraries(nativeLibraries)
      }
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
    val apkPreviewInfo = packageState.apkPreviewInfo
    val source = packageState.analysisSource()
    val sortBySizeMode = isSortBySizeMode()
    val key = DetailLoadJobsState.Key.NATIVE_CHIPS
    loadJobsState.cancel(key)
    val cached = contentState.cachedNativeLibItems(tab, sortBySizeMode)
    publishNative(cached)
    val libraries = contentState.nativeLibraries.value ?: return
    val originals = libraries.itemsByAbi[tab] ?: return
    var resolved = cached
    loadJobsState.matchRules(
      key = key,
      scope = scope,
      hasData = cached != null,
      match = {
        // Reuse resolved ELF data, not the old rule. Validation still needs all
        // names for this ABI and the exact installed/archive/preview source.
        var complete = libraries.complete
        val items = contentResolver.buildChipList(
          source = source,
          apkPreviewInfo = apkPreviewInfo,
          tab = tab,
          items = resolved?.map { it.item } ?: originals,
          sortBySize = sortBySizeMode,
          onIncomplete = { complete = false }
        )
        items to complete
      }
    ) { (items, complete) ->
      resolved = items.takeIf { complete }
      if (complete) {
        contentState.cacheNativeLibItems(tab, sortBySizeMode, items)
      }
      publishNative(items)
    }
  }

  fun probeStatic(scope: CoroutineScope, packageState: DetailPackageState) {
    val packageInfo = packageState.packageInfo
    loadJobsState.readAndMatch(
      key = DetailLoadJobsState.Key.STATIC_LIBS,
      scope = scope,
      hasData = contentState.staticLibItems.value != null,
      read = { _: Collection<LibStringItem>? -> contentResolver.readStaticLibraries(packageInfo) },
      match = { contentResolver.matchLibraries(it, STATIC) },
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
    loadJobsState.readAndMatch(
      key = DetailLoadJobsState.Key.DEX,
      scope = scope,
      hasData = contentState.dexLibItems.value != null,
      read = { _: Collection<LibStringItem>? -> contentResolver.readDex(packageInfo) },
      match = { contentResolver.matchLibraries(it, DEX) },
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
    val source = packageState.analysisSource()
    val preview = packageState.apkPreviewInfo
    val unresolvedComponentFlags = packageState.unresolvedComponentFlags
    val packageName = packageState.packageName()
    loadJobsState.readAndMatch(
      key = DetailLoadJobsState.Key.COMPONENTS,
      scope = scope,
      hasData = contentState.hasComponentsData(),
      read = { previous: AppDetailComponents? -> contentResolver.readComponents(source, preview, unresolvedComponentFlags, previous) },
      complete = { it.complete },
      match = { contentResolver.matchComponents(it, packageName) to it }
    ) { (components, evidence) ->
      val rows = mapOf(
        SERVICE to components.services,
        ACTIVITY to components.activities,
        RECEIVER to components.receivers,
        PROVIDER to components.providers
      )
      val applicationClass = source.info.applicationInfo?.className
      componentGroups.value = SdkGroupingSource(contentResolver.ruleCatalog, rows) { labels ->
        if (evidence.complete) ComponentSdkDetector.detect(rows, packageName, evidence.actionsByComponent, applicationClass, labels) else rows
      }
      if (preview == null) {
        contentState.emitComponents(components) { UiUtils.getRandomColor() }
      } else {
        contentState.emitComponentItems(components)
      }
    }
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
