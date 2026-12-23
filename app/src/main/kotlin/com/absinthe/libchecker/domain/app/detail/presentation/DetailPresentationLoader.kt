package com.absinthe.libchecker.domain.app.detail.presentation

import android.content.Context
import android.content.pm.PackageInfo
import com.absinthe.libchecker.R
import com.absinthe.libchecker.constant.AndroidVersions
import com.absinthe.libchecker.constant.Constants
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.detail.abi.AppDetailAbi
import com.absinthe.libchecker.domain.app.detail.abi.AppDetailAbiLabel
import com.absinthe.libchecker.domain.app.detail.abi.AppDetailAbiLabelData
import com.absinthe.libchecker.domain.app.detail.feature.AppDetailFeatureItemRequest
import com.absinthe.libchecker.domain.app.detail.feature.BuildAppDetailFeatureItemUseCase
import com.absinthe.libchecker.domain.app.detail.feature.GetAppDetailFeaturesUseCase
import com.absinthe.libchecker.domain.app.detail.header.AppDetailHeaderExtraInfo
import com.absinthe.libchecker.domain.app.detail.header.AppDetailHeaderTitleData
import com.absinthe.libchecker.domain.app.detail.header.ArchiveHeaderIdentity
import com.absinthe.libchecker.domain.app.detail.packageinfo.GetAppDetailPackageSizeUseCase
import com.absinthe.libchecker.domain.app.model.FileSizeFormatter
import com.absinthe.libchecker.domain.app.model.PackageInfoFormatter
import com.absinthe.libchecker.domain.app.model.VersionedFeature
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.utils.apk.ApkPreviewInfo
import com.absinthe.libchecker.utils.apk.font.BundledFontEntry
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.getAppName
import com.absinthe.libchecker.utils.extensions.getCompileSdkVersion
import com.absinthe.libchecker.utils.extensions.getVersionString
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DetailPresentationLoader(
  private val context: Context,
  private val sizes: FileSizeFormatter,
  private val installedAppRepository: InstalledAppRepository,
  private val getAppDetailPackageSize: GetAppDetailPackageSizeUseCase,
  private val getAppDetailFeaturesUseCase: GetAppDetailFeaturesUseCase,
  private val buildAppDetailFeatureItemUseCase: BuildAppDetailFeatureItemUseCase
) {

  fun buildAppDetailAbiLabelData(
    abi: Int,
    abiSet: Collection<Int>,
    apkAnalyticsMode: Boolean
  ): AppDetailAbiLabelData {
    val trueAbi = abi.mod(Constants.MULTI_ARCH)
    if (abiSet.isEmpty() || abiSet.contains(Constants.OVERLAY) || abiSet.contains(Constants.ERROR)) {
      return AppDetailAbiLabelData(
        is64Bit = NativeLibraryAnalyzer.isAbi64Bit(trueAbi),
        labels = emptyList()
      )
    }
    val labels = buildList {
      if (abi >= Constants.MULTI_ARCH) {
        add(buildAbiLabel(Constants.MULTI_ARCH, isActive = true, opensMultiArchInfo = true))
      }
      abiSet.filterNot { it == Constants.NO_LIBS }.forEach {
        add(buildAbiLabel(it, isActive = apkAnalyticsMode || it == trueAbi))
      }
    }
    return AppDetailAbiLabelData(
      is64Bit = NativeLibraryAnalyzer.isAbi64Bit(trueAbi),
      labels = labels
    )
  }

  suspend fun buildAppDetailHeaderExtraInfo(
    packageState: DetailPackageState,
    packageInfo: PackageInfo,
    showAndroidVersion: Boolean
  ): AppDetailHeaderExtraInfo {
    val apkPreviewInfo = packageState.apkPreviewInfo
    val preview = packageState.isApkPreview
    val archive = packageState.isApk
    return withContext(Dispatchers.IO) {
      val targetSdkVersion = apkPreviewInfo?.targetSdkVersion ?: packageInfo.applicationInfo?.targetSdkVersion ?: 0
      val minSdkVersion = apkPreviewInfo?.minSdkVersion ?: packageInfo.applicationInfo?.minSdkVersion ?: 0
      val compileSdkVersion = apkPreviewInfo?.compileSdkVersion ?: packageInfo.getCompileSdkVersion()
      val packageSize = getAppDetailPackageSize(packageInfo, apkPreviewInfo, preview, isApk = archive)
      AppDetailHeaderExtraInfo(
        targetSdkInfo = AndroidVersions.formatSdkInfo(targetSdkVersion, showAndroidVersion),
        minSdkInfo = AndroidVersions.formatSdkInfo(minSdkVersion, showAndroidVersion),
        compileSdkInfo = AndroidVersions.formatSdkInfo(compileSdkVersion, showAndroidVersion),
        sizeInfo = sizes.format(context, packageSize.totalSize, showBytes = false),
        hasSplits = packageSize.hasSplits,
        sharedUserId = packageInfo.sharedUserId
      )
    }
  }

  internal suspend fun loadArchiveIdentity(
    packageInfo: PackageInfo,
    source: AnalysisSource.Archive = AnalysisSource.Archive(packageInfo)
  ): ArchiveHeaderIdentity = withContext(Dispatchers.IO) {
    val app = packageInfo.applicationInfo?.let { source.resolveApks(coroutineContext::ensureActive).forResources(it) }
    // PackageManager.getText/getDrawable cache by package and resource ID across archive versions.
    val resources = app?.let { runCatching { context.packageManager.getResourcesForApplication(it) }.getOrNull() }
    val label = app?.nonLocalizedLabel
      ?: app?.labelRes?.takeUnless { it == 0 }?.let { runCatching { resources?.getText(it) }.getOrNull() }
    val icon = app?.icon?.takeUnless { it == 0 }?.let { runCatching { resources?.getDrawable(it, null) }.getOrNull() }
    ArchiveHeaderIdentity(label?.toString()?.trim()?.takeIf(String::isNotBlank) ?: packageInfo.packageName, icon, app)
  }

  fun buildAppDetailHeaderTitleData(
    packageState: DetailPackageState,
    packageInfo: PackageInfo,
    apkAnalyticsMode: Boolean
  ): AppDetailHeaderTitleData {
    val apkPreviewInfo = packageState.apkPreviewInfo
    val packageName = apkPreviewInfo?.packageName ?: packageInfo.packageName
    val appName = packageState.archiveDisplayName
      ?: apkPreviewInfo?.let { context.getString(R.string.apk_preview) }
      ?: packageState.archiveIdentity?.label
      ?: packageInfo.getAppName(context.packageManager)
    return AppDetailHeaderTitleData(
      packageName = packageName,
      appName = appName,
      title = appName ?: context.getString(R.string.detail_label),
      versionInfo = apkPreviewInfo
        ?.let { "${it.versionName} (${it.versionCode})" }
        ?: packageInfo.getVersionString(),
      isAppInfoAvailable = !apkAnalyticsMode || installedAppRepository.isPackageInstalled(packageName),
      archiveIdentity = packageState.archiveIdentity
    )
  }

  fun buildAppDetailFeatureItem(
    featureState: DetailFeatureState,
    feature: VersionedFeature,
    currentFeatureCount: Int,
    apkAnalyticsMode: Boolean,
    canShowInstallSource: Boolean,
    canShowAppIcons: Boolean
  ) = buildAppDetailFeatureItemUseCase(
    AppDetailFeatureItemRequest(
      feature = feature,
      currentFeatureCount = currentFeatureCount,
      apkAnalyticsMode = apkAnalyticsMode,
      canShowInstallSource = canShowInstallSource,
      canShowAppIcons = canShowAppIcons,
      appIcons = featureState.appIcons
    )
  )

  fun initFeatures(
    scope: CoroutineScope,
    featureState: DetailFeatureState,
    source: AnalysisSource
  ) = scope.launch {
    val packageInfo = source.info
    featureState.setLoading(true)
    var fonts = emptyList<BundledFontEntry>()
    try {
      withContext(Dispatchers.IO) {
        getAppDetailFeaturesUseCase(
          source = source,
          onFeature = { feature ->
            withContext(Dispatchers.Main.immediate) {
              if (feature.bundledFonts.isNotEmpty()) {
                fonts = feature.bundledFonts
                featureState.setBundledFonts(packageInfo, fonts)
              }
              featureState.emitFeature(feature)
            }
          },
          onAppIcons = { withContext(Dispatchers.Main.immediate) { featureState.setAppIcons(it) } }
        )
      }
    } finally {
      if (isActive) {
        if (fonts.isEmpty()) featureState.setBundledFonts(packageInfo, emptyList())
        featureState.setLoading(false)
      }
    }
  }

  fun initAbiInfo(
    scope: CoroutineScope,
    featureState: DetailFeatureState,
    packageInfo: PackageInfo,
    apkAnalyticsMode: Boolean,
    archive: AnalysisSource.Archive? = null
  ) = scope.launch {
    withContext(Dispatchers.IO) {
      val members = if (apkAnalyticsMode) (archive ?: AnalysisSource.Archive(packageInfo)).resolveApks(coroutineContext::ensureActive) else null
      getAppDetailAbi(packageInfo, members?.splits)
    }?.let {
      featureState.emitAbiBundle(it)
    }
  }

  fun initAbiInfo(
    scope: CoroutineScope,
    featureState: DetailFeatureState,
    apkPreviewInfo: ApkPreviewInfo
  ) = scope.launch {
    val abiSet = apkPreviewInfo.abiSet
    abiSet.firstOrNull()?.let {
      featureState.emitAbiBundle(buildAppDetailAbi(it, abiSet))
    }
  }

  private fun buildAbiLabel(
    abi: Int,
    isActive: Boolean,
    opensMultiArchInfo: Boolean = false
  ): AppDetailAbiLabel {
    return AppDetailAbiLabel(
      abi = abi,
      isActive = isActive,
      contentDescription = if (abi == Constants.MULTI_ARCH) {
        context.getString(R.string.multiArch)
      } else {
        PackageInfoFormatter.getAbiString(context, abi, showExtraInfo = false)
      },
      is64Bit = NativeLibraryAnalyzer.isAbi64Bit(abi),
      opensMultiArchInfo = opensMultiArchInfo
    )
  }

  private fun getAppDetailAbi(packageInfo: PackageInfo, archiveSplits: List<String>?): AppDetailAbi? {
    val isApk = archiveSplits != null
    val source = runCatching { packageInfo.applicationInfo?.sourceDir }.getOrNull() ?: return null
    val abiSet = NativeLibraryAnalyzer.getAbiSet(
      file = File(source),
      packageInfo = packageInfo,
      isApk = isApk,
      ignoreArch = true,
      archiveSplits = archiveSplits
    ).toSet()
    return buildAppDetailAbi(NativeLibraryAnalyzer.getAbi(packageInfo, isApk = isApk, abiSet = abiSet), abiSet)
  }

  private fun buildAppDetailAbi(abi: Int, abiSet: Collection<Int>): AppDetailAbi {
    return AppDetailAbi(
      abi = abi,
      abiSet = abiSet.sortedByDescending { it == abi || NativeLibraryAnalyzer.isAbi64Bit(it) }
    )
  }
}
