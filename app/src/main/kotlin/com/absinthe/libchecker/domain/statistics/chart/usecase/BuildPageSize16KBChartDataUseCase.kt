package com.absinthe.libchecker.domain.statistics.chart.usecase

import android.content.pm.PackageInfo
import android.os.Trace
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.constant.Constants.MULTI_ARCH
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.apk.ArtifactRevision
import com.absinthe.libchecker.utils.apk.ZipDataOffsetReader
import com.absinthe.libchecker.utils.elf.ElfParser
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.ABI_STRING_MAP
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.ABI_VALUE_TO_INSTRUCTION_SET_MAP
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer.PAGE_SIZE_16_KB
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber

class BuildPageSize16KBChartDataUseCase(
  private val installedAppRepository: InstalledAppRepository
) {
  private val alignmentCache = ConcurrentHashMap<PageSize16KBCacheKey, Alignment>()

  suspend operator fun invoke(
    request: Request,
    onProgress: suspend (Int) -> Unit
  ): PageSize16KBChartData? {
    val targets = if (request.showSystemApps) {
      request.items
    } else {
      request.items.filter { !it.isSystem }
    }
    val support16KB = mutableListOf<LCItem>()
    val notSupport16KB = mutableListOf<LCItem>()
    val noNativeLibs = mutableListOf<LCItem>()
    val coroutineContext = currentCoroutineContext()
    val applicationMap = runCatching { installedAppRepository.getApplicationMap() }.getOrDefault(emptyMap())
    val itemCount = targets.size
    var progress = 0

    targets.forEachIndexed { index, item ->
      coroutineContext.ensureActive()

      runCatching {
        val abi = item.abi.toInt()
        if (NativeLibraryAnalyzer.hasNoNativeLibs(abi)) {
          noNativeLibs.add(item)
          return@runCatching
        }

        val packageInfo = traceSection(TRACE_GET_PACKAGE_INFO) {
          applicationMap[item.packageName] ?: installedAppRepository.getPackageInfo(item.packageName)
        } ?: return@runCatching
        if (is16KBAligned(packageInfo, abi, coroutineContext::ensureActive)) {
          support16KB.add(item)
        } else {
          notSupport16KB.add(item)
        }
      }.onFailure {
        if (it is CancellationException) throw it
        Timber.e(it)
      }

      if (itemCount > 0) {
        val nextProgress = index * 100 / itemCount
        if (nextProgress > progress) {
          progress = nextProgress
          onProgress(progress)
        }
      }
    }

    return PageSize16KBChartData(
      support16KB = support16KB,
      notSupport16KB = notSupport16KB,
      noNativeLibs = noNativeLibs
    )
  }

  data class Request(
    val items: List<LCItem>,
    val showSystemApps: Boolean
  )

  private fun is16KBAligned(packageInfo: PackageInfo, abi: Int, checkCancellation: () -> Unit): Boolean {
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

  private fun checkSource16KBAlignment(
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

  private fun checkApk16KBAlignment(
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
        traceSection(TRACE_OPEN_ZIP) { ZipFileCompat(file) }.use { zipFile ->
          val nativeEntries = traceSection(TRACE_MATCH_ZIP_ENTRIES) {
            zipFile.getZipEntries().asSequence()
              .filter { entry ->
                checkCancellation()
                !entry.isDirectory &&
                  entry.name.endsWith(".so") &&
                  entry.name.startsWith(sourceDir)
              }
              .toList()
          }
          val storedEntryNames = nativeEntries
            .asSequence()
            .filter { it.method == ZipEntry.STORED }
            .map { it.name }
            .toSet()
          val storedEntryOffsets by lazy {
            getZipDataOffsets(file, storedEntryNames, checkCancellation)
          }
          nativeEntries.forEach { entry ->
            checkCancellation()
            val pageSize = parseElfMinPageSize(zipFile, entry, checkCancellation)
            if (pageSize <= 0) {
              onIncomplete()
              return@forEach
            }
            hasNativeLibs = true
            if (pageSize % PAGE_SIZE_16_KB != 0) {
              return@traceSection PageSize16KBScanResult.Incompatible
            }
            val zipAlignment = if (entry.method == ZipEntry.STORED) {
              val dataOffset = storedEntryOffsets[entry.name] ?: run {
                onIncomplete()
                return@traceSection PageSize16KBScanResult.Incompatible
              }
              getZipAlignment(dataOffset)
            } else {
              -1L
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

  private fun parseElfMinPageSize(zipFile: IZipFile, entry: ZipEntry, checkCancellation: () -> Unit): Int {
    return traceSection(TRACE_PARSE_ELF) {
      runCatching {
        ElfParser(zipFile.getInputStream(entry), checkCancellation).use { parser ->
          parser.parseHeader()
          parser.getMinPageSize()
        }
      }.onFailure { if (it is CancellationException) throw it }.getOrDefault(-1)
    }
  }

  private fun getZipDataOffsets(file: File, entryNames: Set<String>, checkCancellation: () -> Unit): Map<String, Long> {
    if (entryNames.isEmpty()) {
      return emptyMap()
    }
    return traceSection(TRACE_ZIP_DATA_OFFSET) {
      ZipDataOffsetReader.read(file, entryNames, checkCancellation)
    }
  }

  private fun getZipAlignment(offset: Long): Long {
    return traceSection(TRACE_ZIP_ALIGNMENT) {
      if (offset > 0L) {
        java.lang.Long.lowestOneBit(offset)
      } else {
        -1L
      }
    }
  }

  private fun checkNativeLibraryDir16KBAlignment(packageInfo: PackageInfo, checkCancellation: () -> Unit): Boolean {
    return traceSection(TRACE_NATIVE_DIR) {
      val nativePath = packageInfo.applicationInfo?.nativeLibraryDir ?: return@traceSection false
      val nativeLibs = File(nativePath).listFiles { file -> file.isFile && file.name.endsWith(".so") }
        ?: return@traceSection false

      var hasNativeLibs = false
      nativeLibs.forEach { lib ->
        checkCancellation()
        val pageSize = runCatching {
          ElfParser(lib, checkCancellation).use { parser ->
            parser.parseHeader()
            parser.getMinPageSize()
          }
        }.onFailure { if (it is CancellationException) throw it }.getOrDefault(-1)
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

  private inline fun <T> traceSection(sectionName: String, block: () -> T): T {
    Trace.beginSection(sectionName)
    return try {
      block()
    } finally {
      Trace.endSection()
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

data class PageSize16KBChartData(
  val support16KB: List<LCItem>,
  val notSupport16KB: List<LCItem>,
  val noNativeLibs: List<LCItem>
)
