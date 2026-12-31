package com.absinthe.libchecker.data.statistics

import android.content.pm.PackageInfo
import com.absinthe.libchecker.constant.Constants.MULTI_ARCH
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.statistics.chart.usecase.PageSizeChartSource
import com.absinthe.libchecker.domain.statistics.chart.usecase.PageSizeReader
import com.absinthe.libchecker.domain.statistics.chart.usecase.PageSizeSupport
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.apk.ArtifactRevision
import com.absinthe.libchecker.utils.elf.NativeArchive
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.ABI_STRING_MAP
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.ABI_VALUE_TO_INSTRUCTION_SET_MAP
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.PAGE_SIZE_16_KB
import com.absinthe.libchecker.utils.elf.readElfLayout
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.traceSection
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import kotlinx.coroutines.CancellationException
import timber.log.Timber

internal class AndroidPageSizeChartSource(
  private val installedAppRepository: InstalledAppRepository
) : PageSizeChartSource {
  private val alignmentCache = ConcurrentHashMap<PageSize16KBCacheKey, Alignment>()

  override fun openReader(): PageSizeReader {
    val applicationMap = runCatching { installedAppRepository.getApplicationMap() }.getOrElseRecoverable { emptyMap() }
    return PageSizeReader { item, checkCancellation ->
      runCatching {
        val abi = item.abi.toInt()
        if (NativeLibraryAnalyzer.hasNoNativeLibs(abi)) return@runCatching PageSizeSupport.NO_NATIVE_LIBS
        val packageInfo = traceSection(TRACE_GET_PACKAGE_INFO) {
          applicationMap[item.packageName] ?: installedAppRepository.getPackageInfo(item.packageName)
        } ?: return@runCatching null
        if (is16KBAligned(packageInfo, abi, checkCancellation)) PageSizeSupport.ALIGNED else PageSizeSupport.NOT_ALIGNED
      }.getOrElse {
        if (it is CancellationException) throw it
        Timber.e(it)
        null
      }
    }
  }

  private suspend fun is16KBAligned(packageInfo: PackageInfo, abi: Int, checkCancellation: () -> Unit): Boolean {
    val sourceDir = packageInfo.applicationInfo?.sourceDir ?: return false
    val sourceFile = File(sourceDir)
    if (sourceFile.exists().not()) {
      return false
    }

    val splits = getAbiSplitFiles(packageInfo, abi)
    val revision = ArtifactRevision.capture(packageInfo.lastUpdateTime, listOf(sourceFile) + splits)
    val key = PageSize16KBCacheKey(packageInfo.packageName, abi)
    alignmentCache[key]?.takeIf { it.revision == revision }?.let { return it.aligned }

    var complete = true
    val aligned = traceSection(TRACE_CHECK_SOURCE) {
      checkSource16KBAlignment(packageInfo, abi, sourceFile, splits, checkCancellation) { complete = false }
    }
    if (complete && revision.isCurrent()) alignmentCache[key] = Alignment(revision, aligned)
    return aligned
  }

  private suspend fun checkSource16KBAlignment(
    packageInfo: PackageInfo,
    abi: Int,
    sourceFile: File,
    abiSplitFiles: List<File>,
    checkCancellation: () -> Unit,
    onIncomplete: () -> Unit
  ): Boolean {
    when (
      traceSection(TRACE_CHECK_BASE_SOURCE) {
        checkApk16KBAlignment(sourceFile, abi, checkCancellation, onIncomplete)
      }
    ) {
      PageSize16KBScanResult.Compatible -> return true
      PageSize16KBScanResult.Incompatible -> return false
      PageSize16KBScanResult.NoNativeLibs -> Unit
    }

    var hasSplitNativeLibs = false
    abiSplitFiles.forEach { split ->
      checkCancellation()
      when (traceSection(TRACE_CHECK_SPLIT_SOURCE) { checkApk16KBAlignment(split, abi, checkCancellation, onIncomplete) }) {
        PageSize16KBScanResult.Compatible -> hasSplitNativeLibs = true
        PageSize16KBScanResult.Incompatible -> return false
        PageSize16KBScanResult.NoNativeLibs -> Unit
      }
    }
    if (hasSplitNativeLibs) {
      return true
    }

    // Extracted libraries can change independently of the APK revision.
    onIncomplete()
    return checkNativeLibraryDir16KBAlignment(packageInfo, checkCancellation)
  }

  private fun getAbiSplitFiles(packageInfo: PackageInfo, abi: Int): List<File> {
    val instructionSet = ABI_VALUE_TO_INSTRUCTION_SET_MAP[abi] ?: return emptyList()
    return PackageUtils.getSplitsSourceDir(packageInfo)
      ?.asSequence()
      ?.filter { split -> split.substringAfterLast(File.separator).contains(instructionSet) }
      ?.map(::File)
      ?.toList()
      .orEmpty()
  }

  private suspend fun checkApk16KBAlignment(
    file: File,
    abi: Int,
    checkCancellation: () -> Unit,
    onIncomplete: () -> Unit
  ): PageSize16KBScanResult {
    checkCancellation()
    if (file.exists().not() || file.canRead().not()) {
      onIncomplete()
      return PageSize16KBScanResult.NoNativeLibs
    }
    val abiString = ABI_STRING_MAP[abi % MULTI_ARCH] ?: return PageSize16KBScanResult.NoNativeLibs
    val sourceDir = "lib$APK_ENTRY_SEPARATOR$abiString"
    return traceSection(TRACE_SCAN_APK) {
      var hasNativeLibs = false

      runCatching {
        traceSection(TRACE_OPEN_ZIP) { NativeArchive.open(file, checkCancelled = checkCancellation) }.use { zip ->
          val nativeEntries = traceSection(TRACE_MATCH_ZIP_ENTRIES) { zip.entries(sourceDir) }
          var offsets: Map<String, Long>? = null
          nativeEntries.forEach { entry ->
            checkCancellation()
            val layout = traceSection(TRACE_PARSE_ELF) { zip.layout(entry) }
            if (zip.hasPartialLayout) {
              onIncomplete()
              return@traceSection PageSize16KBScanResult.Incompatible
            }
            val pageSize = layout.pageSize
            if (pageSize <= 0) {
              onIncomplete()
              return@forEach
            }
            hasNativeLibs = true
            if (pageSize % PAGE_SIZE_16_KB != 0) {
              return@traceSection PageSize16KBScanResult.Incompatible
            }
            val zipAlignment = if (entry.method == ZipEntry.STORED && layout.zipAlignment < 0) {
              val stored = offsets ?: traceSection(TRACE_ZIP_DATA_OFFSET) {
                zip.offsets(nativeEntries.filter { it.method == ZipEntry.STORED })
              }.also { offsets = it }
              val dataOffset = stored[entry.name] ?: run {
                onIncomplete()
                return@traceSection PageSize16KBScanResult.Incompatible
              }
              traceSection(TRACE_ZIP_ALIGNMENT) { NativeArchive.alignment(dataOffset) }
            } else {
              layout.zipAlignment
            }
            if (zipAlignment > 0L && zipAlignment < PAGE_SIZE_16_KB) {
              return@traceSection PageSize16KBScanResult.Incompatible
            }
          }
        }
      }.getOrElse { e ->
        onIncomplete()
        when (e) {
          is OutOfMemoryError -> {
            Timber.w(e, "Failed to check 16 KB page-size alignment from ${file.absolutePath}")
            return@traceSection PageSize16KBScanResult.Incompatible
          }

          is CancellationException -> {
            throw e
          }

          is Exception -> {
            Timber.w(e, "Failed to check 16 KB page-size alignment from ${file.absolutePath}")
            return@traceSection PageSize16KBScanResult.Incompatible
          }

          else -> throw e
        }
      }

      if (hasNativeLibs) {
        PageSize16KBScanResult.Compatible
      } else {
        PageSize16KBScanResult.NoNativeLibs
      }
    }
  }

  private suspend fun checkNativeLibraryDir16KBAlignment(packageInfo: PackageInfo, checkCancellation: () -> Unit): Boolean {
    return traceSection(TRACE_NATIVE_DIR) {
      val nativePath = packageInfo.applicationInfo?.nativeLibraryDir ?: return@traceSection false
      val nativeLibs = File(nativePath).listFiles { file -> file.isFile && file.name.endsWith(".so") }
        ?: return@traceSection false

      var hasNativeLibs = false
      nativeLibs.forEach { lib ->
        checkCancellation()
        var partial = false
        val pageSize = lib.readElfLayout(checkCancellation) { partial = true }.pageSize
        if (partial) return@traceSection false
        if (pageSize <= 0) {
          return@forEach
        }
        hasNativeLibs = true
        if (pageSize % PAGE_SIZE_16_KB != 0) {
          return@traceSection false
        }
      }
      hasNativeLibs
    }
  }

  private data class PageSize16KBCacheKey(val packageName: String, val abi: Int)
  private data class Alignment(val revision: ArtifactRevision, val aligned: Boolean)

  private enum class PageSize16KBScanResult {
    Compatible,
    Incompatible,
    NoNativeLibs
  }

  private companion object {
    private const val APK_ENTRY_SEPARATOR = '/'
    private const val TRACE_GET_PACKAGE_INFO = "LC 16KB getPackageInfo"
    private const val TRACE_CHECK_SOURCE = "LC 16KB checkSource"
    private const val TRACE_CHECK_BASE_SOURCE = "LC 16KB checkBaseSource"
    private const val TRACE_CHECK_SPLIT_SOURCE = "LC 16KB checkSplitSource"
    private const val TRACE_SCAN_APK = "LC 16KB scanApk"
    private const val TRACE_OPEN_ZIP = "LC 16KB openZip"
    private const val TRACE_MATCH_ZIP_ENTRIES = "LC 16KB matchZipEntries"
    private const val TRACE_PARSE_ELF = "LC 16KB parseElf"
    private const val TRACE_ZIP_DATA_OFFSET = "LC 16KB zipDataOffset"
    private const val TRACE_ZIP_ALIGNMENT = "LC 16KB zipAlign"
    private const val TRACE_NATIVE_DIR = "LC 16KB nativeDir"
  }
}
