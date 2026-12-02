package com.absinthe.libchecker.domain.app.detail.presentation.content

import com.absinthe.libchecker.database.entity.Features
import com.absinthe.libchecker.domain.app.detail.content.DetailContentResolver
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.app.detail.presentation.DetailContentState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailFeatureState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailLoadJobsState
import com.absinthe.libchecker.domain.app.detail.presentation.DetailPackageState
import com.absinthe.libchecker.domain.app.detail.trace.TRACE_DETAIL_NATIVE_INIT_USE_CASE
import com.absinthe.libchecker.domain.app.detail.trace.traceDetailSection
import com.absinthe.libchecker.domain.app.detail.ui.MODE_SORT_BY_SIZE
import com.absinthe.libchecker.domain.app.model.VersionedFeature
import com.absinthe.libchecker.domain.app.repository.AppDetailSettingsRepository
import com.absinthe.libchecker.utils.UiUtils
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

class DetailContentLoader(
  private val contentResolver: DetailContentResolver,
  private val appDetailSettingsRepository: AppDetailSettingsRepository
) {
  val contentState = DetailContentState()
  private val loadJobsState = DetailLoadJobsState()
  private var nativeChipJob: Job? = null

  suspend fun refreshRuleLabels() {
    // Finish loads started under the old preference before replacing their prepared labels.
    loadJobsState.awaitCurrentLoads()
    nativeChipJob?.join()
    contentState.refreshRuleLabels()
  }

  fun reset() {
    nativeChipJob?.cancel()
    nativeChipJob = null
    loadJobsState.cancelAll()
    contentState.reset()
    contentResolver.clearNativeCaches()
  }

  fun initSoAnalysisData(
    scope: CoroutineScope,
    featureState: DetailFeatureState,
    packageState: DetailPackageState
  ) {
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.NATIVE_LIBS,
      scope = scope,
      hasData = contentState.nativeLibItems.value != null,
      load = {
        val abiBundle = featureState.abiBundleStateFlow.value
          ?: featureState.abiBundleStateFlow.filterNotNull().first()
        traceDetailSection(TRACE_DETAIL_NATIVE_INIT_USE_CASE) {
          contentResolver.getNativeLibraries(
            packageInfo = packageState.packageInfo,
            apkPreviewInfo = packageState.apkPreviewInfo,
            isApk = packageState.isApk,
            isApkPreview = packageState.isApkPreview,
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
    val sortBySizeMode = isSortBySizeMode()
    nativeChipJob?.cancel()
    nativeChipJob = null
    contentState.cachedNativeLibItems(tab, sortBySizeMode)?.let { cachedItems ->
      scope.launch {
        contentState.nativeLibItems.emit(cachedItems)
      }
      return
    }
    contentState.nativeLibItemsFor(tab)?.let {
      nativeChipJob = scope.launch {
        val items = withContext(Dispatchers.IO) {
          contentResolver.buildChipList(
            packageInfo = packageState.packageInfo,
            apkPreviewInfo = packageState.apkPreviewInfo,
            isApkPreview = packageState.isApkPreview,
            tab = tab,
            items = it,
            sortBySize = sortBySizeMode
          )
        }
        contentState.cacheNativeLibItems(tab, sortBySizeMode, items)
        contentState.nativeLibItems.emit(items)
      }
    }
  }

  fun initStaticData(
    scope: CoroutineScope,
    packageState: DetailPackageState
  ) {
    val sortBySizeMode = isSortBySizeMode()
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.STATIC_LIBS,
      scope = scope,
      hasData = contentState.staticLibItems.value != null,
      load = {
        contentResolver.getStaticLibraryChips(
          packageInfo = packageState.packageInfo,
          sortBySizeMode = sortBySizeMode
        )
      },
      publish = contentState.staticLibItems::emit
    )
  }

  suspend fun loadStaticLibraryTabItems(
    packageState: DetailPackageState,
    packageName: String
  ): List<LibStringItemChip> {
    return contentResolver.getStaticLibraryTabItems(
      packageInfo = packageState.packageInfo,
      packageName = packageName,
      sortBySizeMode = isSortBySizeMode()
    )
  }

  fun initMetaDataData(
    scope: CoroutineScope,
    packageState: DetailPackageState
  ) {
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.METADATA,
      scope = scope,
      hasData = contentState.metaDataItems.value != null,
      load = {
        contentResolver.getMetadataChips(
          packageInfo = packageState.packageInfo,
          apkPreviewInfo = packageState.apkPreviewInfo,
          isApkPreview = packageState.isApkPreview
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
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.PERMISSIONS,
      scope = scope,
      hasData = contentState.permissionsItems.value != null,
      load = {
        contentResolver.getPermissionChips(
          packageInfo = packageState.packageInfo,
          apkPreviewInfo = packageState.apkPreviewInfo,
          isApk = packageState.isApk,
          isApkPreview = packageState.isApkPreview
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
    val sortBySizeMode = isSortBySizeMode()
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.DEX,
      scope = scope,
      hasData = contentState.dexLibItems.value != null,
      load = {
        contentResolver.getDexChips(
          packageInfo = packageState.packageInfo,
          sortBySizeMode = sortBySizeMode
        )
      },
      publish = contentState.dexLibItems::emit
    )
  }

  fun cancelInitDexDataJob() {
    loadJobsState.cancel(DetailLoadJobsState.Key.DEX)
  }

  fun initSignatures(
    scope: CoroutineScope,
    packageState: DetailPackageState
  ) {
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.SIGNATURES,
      scope = scope,
      hasData = contentState.signatures.value != null,
      load = {
        contentResolver.getSignatureChips(packageState.packageInfo, packageState.isApk)
      },
      publish = contentState.signatures::emit
    )
  }

  fun initComponentsData(
    scope: CoroutineScope,
    packageState: DetailPackageState
  ) {
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.COMPONENTS,
      scope = scope,
      hasData = contentState.hasComponentsData(),
      load = {
        try {
          contentResolver.getComponentChips(
            packageState.packageInfo,
            packageState.isApk,
            packageState.unresolvedComponentFlags
          )
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          Timber.e(e)
          null
        }
      }
    ) { components ->
      if (components != null) contentState.emitComponents(components) { UiUtils.getRandomColor() }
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
    contentState.resetAbilities()
    loadJobsState.launchIfNeeded(
      key = DetailLoadJobsState.Key.ABILITIES,
      scope = scope,
      hasData = false,
      load = { runCatching { contentResolver.getAbilityChips(packageName) }.onFailure { Timber.e(it) }.getOrDefault(emptyMap()) },
      publish = contentState::emitAbilities
    )
  }

  private fun isSortBySizeMode(): Boolean {
    return appDetailSettingsRepository.sortMode == MODE_SORT_BY_SIZE
  }
}
