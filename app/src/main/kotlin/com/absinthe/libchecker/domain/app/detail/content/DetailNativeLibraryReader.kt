package com.absinthe.libchecker.domain.app.detail.content

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.annotation.ET_NOT_SET
import com.absinthe.libchecker.constant.Constants.ERROR
import com.absinthe.libchecker.constant.Constants.MULTI_ARCH
import com.absinthe.libchecker.constant.Constants.NO_LIBS
import com.absinthe.libchecker.constant.Constants.OVERLAY
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.detail.abi.AppDetailAbi
import com.absinthe.libchecker.domain.app.detail.abi.getAppDetailAbi
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.domain.app.detail.trace.TRACE_DETAIL_NATIVE_ACTIVITY_NAMES
import com.absinthe.libchecker.domain.app.detail.trace.TRACE_DETAIL_NATIVE_LIBS
import com.absinthe.libchecker.domain.app.detail.trace.TRACE_DETAIL_PARSE_SELECTED_ABI
import com.absinthe.libchecker.domain.app.detail.trace.TRACE_DETAIL_PRELOAD_NATIVE_LIB_NAMES
import com.absinthe.libchecker.domain.app.detail.trace.TRACE_DETAIL_SOURCE_LIBS
import com.absinthe.libchecker.domain.app.detail.trace.TRACE_DETAIL_SUPPORTS_16KB
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.apk.ApkPreviewInfo
import com.absinthe.libchecker.utils.apk.ArtifactRevision
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.ABI_STRING_MAP
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.STRING_ABI_MAP
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.is16KBAligned
import com.absinthe.libchecker.utils.manifest.ApplicationReader
import com.absinthe.libchecker.utils.traceSection
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import timber.log.Timber

private const val NATIVE_ACTIVITY_CLASS_NAME = "android.app.NativeActivity"
private const val NATIVE_ACTIVITY_LIB_NAME_METADATA = "android.app.lib_name"
private const val ZYGOTE_PRELOAD_NATIVE_LIB_PROPERTY = "zygotePreloadNativeLib"

internal class DetailNativeLibraryReader(private val installedAppRepository: InstalledAppRepository) {
  // Retain only the offsets the normal alignment scan already resolved, scoped to this analysis.
  private val offsets = ConcurrentHashMap<File, Pair<ArtifactRevision, Map<String, Long>>>()

  fun storedOffsets(file: File, revision: ArtifactRevision): Map<String, Long> = offsets[file]?.takeIf { it.first == revision }?.second.orEmpty()

  @Volatile private var nativeMetadataCache: Pair<NativeMetadataCacheKey, NativeMetadata>? = null

  fun getNativeLibraries(
    source: AnalysisSource,
    apkPreviewInfo: ApkPreviewInfo?,
    abi: Int,
    checkCancelled: () -> Unit
  ): AppDetailNativeLibraries = traceSection(TRACE_DETAIL_NATIVE_LIBS) {
    val packageInfo = source.info
    val isApkPreview = source is AnalysisSource.Preview
    val isApk = source is AnalysisSource.Archive
    var recoveredAbi: AppDetailAbi? = null
    var complete = true
    var revision: ArtifactRevision? = null
    val itemsByAbi = traceSection(TRACE_DETAIL_SOURCE_LIBS) read@{
      if (!isApkPreview && apkPreviewInfo == null) {
        val members = source.resolveApks(checkCancelled)
        revision = members.revision
        complete = members.complete
        // Retry a failed probe against exactly the files used for this read.
        // The tab, ELF parse and header must all use the recovered ABI together.
        if (abi == ERROR) {
          val retry = getAppDetailAbi(packageInfo, isApk, members, checkCancelled)
          if (retry == null || ERROR in retry.abiSet) {
            complete = false
            return@read emptyMap()
          }
          recoveredAbi = retry
        }
        val selected = recoveredAbi?.abi ?: abi
        val specifiedAbi = selected.takeIf { it == NO_LIBS || it == OVERLAY }
        NativeLibraryAnalyzer.getSourceLibs(
          packageInfo = packageInfo,
          specifiedAbi = specifiedAbi.takeUnless { isApk && it == NO_LIBS && members.splits.isNotEmpty() },
          parseElf = false,
          parseElfForAbi = selected.takeIf { it % MULTI_ARCH in ABI_STRING_MAP },
          includeNativeLibsDir = !isApk,
          splitPaths = members.splits,
          onStoredEntries = { file, entries -> offsets[file] = members.revision to entries },
          onIncomplete = { complete = false },
          checkCancelled = checkCancelled
        ).also { if (!members.revision.isCurrent()) complete = false }
      } else {
        apkPreviewInfo?.nativeLibs.orEmpty().map {
          ABI_STRING_MAP[it.key]!! to it.value.map { value ->
            LibStringItem(
              name = value.first,
              size = value.second.toLong()
            )
          }
        }.toMap()
      }
    }
    val selectedAbiTab = ABI_STRING_MAP[(recoveredAbi?.abi ?: abi) % MULTI_ARCH]
    val selectedAbiItems = itemsByAbi[selectedAbiTab]
    AppDetailNativeLibraries(
      itemsByAbi = itemsByAbi,
      recoveredAbi = recoveredAbi.takeIf { complete },
      revision = revision,
      complete = complete,
      selectedAbiSupports16KbPageSize = complete && traceSection(TRACE_DETAIL_SUPPORTS_16KB) {
        selectedAbiItems?.let {
          !isApkPreview && packageInfo.is16KBAligned(libs = it, isApk = isApk)
        } ?: false
      }
    )
  }

  fun resolveNativeLibItemsForTab(
    source: AnalysisSource,
    apkPreviewInfo: ApkPreviewInfo?,
    tab: String,
    items: List<LibStringItem>,
    checkCancelled: () -> Unit,
    onIncomplete: () -> Unit
  ): List<LibStringItem> {
    if (source is AnalysisSource.Preview || apkPreviewInfo != null) return items
    val members = source.resolveApks(checkCancelled)
    if (!members.complete) onIncomplete()
    if (items.none { it.elfInfo.elfType == ET_NOT_SET }) return items

    val abi = STRING_ABI_MAP[tab] ?: return items
    return traceSection(TRACE_DETAIL_PARSE_SELECTED_ABI) {
      NativeLibraryAnalyzer.getSourceLibs(
        packageInfo = source.info,
        specifiedAbi = abi,
        includeNativeLibsDir = source is AnalysisSource.Installed,
        splitPaths = members.splits,
        onStoredEntries = { file, entries -> offsets[file] = members.revision to entries },
        onIncomplete = onIncomplete,
        checkCancelled = checkCancelled,
        parseElf = true
      ).also { if (!members.revision.isCurrent()) onIncomplete() }[tab]?.takeIf { it.isNotEmpty() } ?: items
    }
  }

  private fun getNativeActivityLibNames(source: AnalysisSource): Set<String>? {
    if (source is AnalysisSource.Preview) {
      return emptySet()
    }
    val packageInfo = source.info
    val activityPackageInfo = if (source is AnalysisSource.Archive || packageInfo.activities != null) {
      packageInfo
    } else {
      installedAppRepository.getPackageInfo(
        packageInfo.packageName,
        PackageManager.GET_ACTIVITIES or PackageManager.GET_META_DATA,
        resolveFrozenArchiveInfo = false
      )
    } ?: return null

    return activityPackageInfo.activities.orEmpty()
      .asSequence()
      .filter { it.name == NATIVE_ACTIVITY_CLASS_NAME }
      .mapNotNull { it.metaData?.getString(NATIVE_ACTIVITY_LIB_NAME_METADATA) }
      .filter { it.isNotBlank() }
      .map { it.toNativeLibFileName() }
      .toSet()
  }

  fun getNativeMetadata(
    source: AnalysisSource,
    apkPreviewInfo: ApkPreviewInfo?,
    onIncomplete: () -> Unit = {}
  ): NativeMetadata {
    val packageInfo = source.info
    val isApkPreview = source is AnalysisSource.Preview
    val sourceFile = packageInfo.applicationInfo?.sourceDir?.let(::File)
    val cacheKey = NativeMetadataCacheKey(
      packageName = apkPreviewInfo?.packageName ?: packageInfo.packageName,
      revision = ArtifactRevision.capture(packageInfo.lastUpdateTime, listOfNotNull(sourceFile)),
      previewPreload = apkPreviewInfo?.appProps?.get(ZYGOTE_PRELOAD_NATIVE_LIB_PROPERTY),
      sourceType = source.javaClass
    )
    nativeMetadataCache?.takeIf { it.first == cacheKey }?.let { return it.second }

    val activities = traceSection(TRACE_DETAIL_NATIVE_ACTIVITY_NAMES) {
      getNativeActivityLibNames(source)
    }
    val preload = traceSection(TRACE_DETAIL_PRELOAD_NATIVE_LIB_NAMES) {
      getZygotePreloadNativeLibNames(packageInfo, apkPreviewInfo)
    }
    val metadata = NativeMetadata(activities.orEmpty(), preload.orEmpty())
    if (activities != null && preload != null && cacheKey.revision.isCurrent()) {
      nativeMetadataCache = cacheKey to metadata
    } else if (!isApkPreview) {
      onIncomplete()
    }
    return metadata
  }

  private fun getZygotePreloadNativeLibNames(
    packageInfo: PackageInfo,
    apkPreviewInfo: ApkPreviewInfo?
  ): Set<String>? {
    if (!OsUtils.atLeastCinnamonBun()) {
      return emptySet()
    }

    val preloadNativeLib = apkPreviewInfo?.appProps?.get(ZYGOTE_PRELOAD_NATIVE_LIB_PROPERTY)
      ?: packageInfo.applicationInfo?.sourceDir?.let { sourceDir ->
        runCatching {
          ApplicationReader.getManifestProperties(File(sourceDir))[ZYGOTE_PRELOAD_NATIVE_LIB_PROPERTY]?.toString()
        }.getOrElse { error ->
          if (error is CancellationException) throw error
          Timber.e(error)
          return null
        }
      }
      ?: return emptySet()

    return preloadNativeLib
      .takeIf { it.isNotBlank() }
      ?.let { setOf(it.toNativeLibFileName()) }
      ?: emptySet()
  }

  private fun String.toNativeLibFileName(): String {
    val normalizedName = trim()
      .substringAfterLast('/')
      .removePrefix("lib")
      .removeSuffix(".so")
    return "lib$normalizedName.so"
  }

  data class NativeMetadata(
    val nativeActivityLibNames: Set<String>,
    val preloadNativeLibNames: Set<String>
  )

  private data class NativeMetadataCacheKey(
    val packageName: String,
    val revision: ArtifactRevision,
    val previewPreload: String?,
    val sourceType: Class<out AnalysisSource>
  )
}

internal data class AppDetailNativeLibraries(
  val itemsByAbi: Map<String, List<LibStringItem>>,
  val selectedAbiSupports16KbPageSize: Boolean,
  val complete: Boolean,
  val revision: ArtifactRevision? = null,
  val recoveredAbi: AppDetailAbi? = null
)
