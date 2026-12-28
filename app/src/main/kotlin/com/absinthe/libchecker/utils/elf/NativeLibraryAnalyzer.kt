package com.absinthe.libchecker.utils.elf

import android.content.pm.ApplicationInfo
import android.content.pm.ApplicationInfoHidden
import android.content.pm.PackageInfo
import android.os.Build
import android.os.Process
import com.absinthe.libchecker.annotation.ET_NOT_ELF
import com.absinthe.libchecker.compat.IZipFile
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.constant.Constants.ARMV5
import com.absinthe.libchecker.constant.Constants.ARMV5_STRING
import com.absinthe.libchecker.constant.Constants.ARMV7
import com.absinthe.libchecker.constant.Constants.ARMV7_STRING
import com.absinthe.libchecker.constant.Constants.ARMV7_STRING_UNDERLINE
import com.absinthe.libchecker.constant.Constants.ARMV8
import com.absinthe.libchecker.constant.Constants.ARMV8_STRING
import com.absinthe.libchecker.constant.Constants.ARMV8_STRING_UNDERLINE
import com.absinthe.libchecker.constant.Constants.ERROR
import com.absinthe.libchecker.constant.Constants.MIPS
import com.absinthe.libchecker.constant.Constants.MIPS64
import com.absinthe.libchecker.constant.Constants.MIPS64_STRING
import com.absinthe.libchecker.constant.Constants.MIPS_STRING
import com.absinthe.libchecker.constant.Constants.MULTI_ARCH
import com.absinthe.libchecker.constant.Constants.NO_LIBS
import com.absinthe.libchecker.constant.Constants.OVERLAY
import com.absinthe.libchecker.constant.Constants.RISCV32
import com.absinthe.libchecker.constant.Constants.RISCV64
import com.absinthe.libchecker.constant.Constants.RISCV64_STRING
import com.absinthe.libchecker.constant.Constants.RISCV_STRING
import com.absinthe.libchecker.constant.Constants.X86
import com.absinthe.libchecker.constant.Constants.X86_64
import com.absinthe.libchecker.constant.Constants.X86_64_STRING
import com.absinthe.libchecker.constant.Constants.X86_STRING
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.utils.FileUtils
import com.absinthe.libchecker.utils.FreezeUtils
import com.absinthe.libchecker.utils.apk.ZipDataOffsetReader
import com.absinthe.libchecker.utils.elf.ElfInfo
import com.absinthe.libchecker.utils.elf.ElfParser
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import com.absinthe.libchecker.utils.extensions.isOverlay
import com.absinthe.libchecker.utils.manifest.ManifestReader
import com.absinthe.libchecker.utils.traceSection
import com.absinthe.libraries.utils.manager.TimeRecorder
import dev.rikka.tools.refine.Refine
import java.io.File
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import okio.source
import timber.log.Timber

object NativeLibraryAnalyzer {
  private data class NativeZipEntries(
    val entries: List<ZipEntry>,
    val storedEntryNames: Set<String>
  )

  /**
   * Get native libraries of an app
   * @param packageInfo PackageInfo
   * @param specifiedAbi Specify an ABI
   * @return List of LibStringItem
   */
  fun getNativeDirLibs(packageInfo: PackageInfo, specifiedAbi: Int? = null, parseElf: Boolean = false, checkCancelled: () -> Unit = {}): List<LibStringItem> {
    if (specifiedAbi == null && !parseElf) return readNativeDirLibs(packageInfo, checkCancelled) {}
    checkCancelled()
    val extracted = extractedNativeLibs(packageInfo, parseElf, checkCancelled = checkCancelled)
    if (extracted.isNotEmpty()) return extracted

    val abi = specifiedAbi ?: runCatching { getAbi(packageInfo, checkCancelled = checkCancelled) }.getOrElse {
      if (it is CancellationException) throw it
      return emptyList()
    }

    if (abi == ERROR || abi == NO_LIBS || abi == OVERLAY) {
      return emptyList()
    }
    val sourceDir = ABI_STRING_MAP[abi % MULTI_ARCH]
    val libs = getSourceLibs(
      packageInfo = packageInfo,
      specifiedAbi = abi,
      includeNativeLibsDir = false,
      parseElf = parseElf,
      checkCancelled = checkCancelled
    )[sourceDir] ?: emptyList()
    return libs.distinctBy { it.name }
  }

  // Positive matches survive a partial scan; only a complete scan can prove absence.
  internal fun readNativeDirLibs(
    packageInfo: PackageInfo,
    checkCancelled: () -> Unit,
    splitPaths: List<String>? = null,
    onIncomplete: () -> Unit
  ): List<LibStringItem> {
    checkCancelled()
    val extracted = extractedNativeLibs(packageInfo, false, onIncomplete, checkCancelled)
    if (extracted.isNotEmpty()) return extracted
    return getDefaultAbiNativeLibs(packageInfo, splitPaths, checkCancelled, onIncomplete).distinctBy { it.name }
  }

  private fun extractedNativeLibs(
    packageInfo: PackageInfo,
    parseElf: Boolean,
    onIncomplete: () -> Unit = {},
    checkCancelled: () -> Unit
  ): List<LibStringItem> {
    val nativePath = packageInfo.applicationInfo?.nativeLibraryDir ?: return emptyList()
    val directory = File(nativePath)
    val files = directory.listFiles() ?: run {
      // APKs with unextracted libraries normally have no directory.
      if (directory.exists()) onIncomplete()
      return emptyList()
    }
    return files.asSequence()
      .filter {
        checkCancelled()
        it.isFile && it.name.endsWith(".so")
      }
      .map {
        LibStringItem(
          name = it.name,
          size = FileUtils.getFileSize(it),
          elfInfo = parseNativeDirElfInfo(it, parseElf, checkCancelled),
          source = it.path
        )
      }
      .toList()
  }

  internal fun snapshotNativeInfo(
    info: PackageInfo,
    knownAbi: Int?,
    entries: Map<String, List<ZipEntry>>,
    archiveSplits: List<String>? = null
  ): Pair<Int, List<LibStringItem>> {
    val base = info.applicationInfo?.sourceDir
    val baseEntries = base?.let(entries::get)
    val isApk = archiveSplits != null
    if (baseEntries == null && !isApk) {
      val abi = knownAbi ?: getAbi(info)
      return abi to getNativeDirLibs(info, abi)
    }
    if (base == null) return ERROR to emptyList()
    var selectionComplete = true
    val splitPaths = archiveSplits ?: installedSplits(info, onIncomplete = { selectionComplete = false })
    val abi = knownAbi ?: getAbi(
      info,
      isApk = isApk,
      abiSet = scanAbiSet(
        File(base),
        info,
        isApk,
        ignoreArch = true,
        indexedBase = baseEntries,
        archiveSplits = splitPaths,
        indexedSplits = entries,
        selectionComplete = selectionComplete
      )
    )
    if (!isApk) {
      val extracted = extractedNativeLibs(info, parseElf = false) {}
      if (extracted.isNotEmpty()) return abi to extracted
    }
    if (abi == ERROR || abi == NO_LIBS || abi == OVERLAY) return abi to emptyList()
    val abiName = ABI_STRING_MAP[abi % MULTI_ARCH] ?: return abi to emptyList()
    if (baseEntries == null || splitPaths.any { it !in entries }) {
      if (!isApk) return abi to getNativeDirLibs(info, abi)
      return abi to getSourceLibs(info, abi, includeNativeLibsDir = false, parseElf = false, splitPaths = splitPaths)[abiName].orEmpty()
    }
    val prefix = "lib/$abiName/"
    val libs = (sequenceOf(baseEntries) + splitPaths.asSequence().map(entries::getValue))
      .flatten()
      .filter { it.name.startsWith(prefix) }
      .distinctBy { getApkLibEntryFileName(it.name) }
      .map { LibStringItem(getApkLibEntryFileName(it.name), it.size, elfInfo = ElfInfo()) }
      .toList()
    return abi to libs
  }

  // Collect records during ABI discovery so neither the base nor a selected
  // split has to be opened twice for the default, non-ELF path.
  private fun getDefaultAbiNativeLibs(
    packageInfo: PackageInfo,
    splitPaths: List<String>?,
    checkCancelled: () -> Unit,
    onIncomplete: () -> Unit
  ): List<LibStringItem> {
    if (packageInfo.isArchivedPackage()) return emptyList()
    val sourceDir = packageInfo.applicationInfo?.sourceDir ?: run {
      onIncomplete()
      return emptyList()
    }
    val libraries = mutableMapOf<String, MutableList<LibStringItem>>()
    val abiSet = runCatching {
      if (packageInfo.isOverlay()) return emptyList()
      scanAbiSet(
        file = File(sourceDir),
        packageInfo = packageInfo,
        isApk = false,
        ignoreArch = true,
        checkCancelled = checkCancelled,
        archiveSplits = splitPaths,
        onIncomplete = onIncomplete
      ) { entry, abiName ->
        libraries.getOrPut(abiName) { mutableListOf() }.add(
          LibStringItem(name = getApkLibEntryFileName(entry.name), size = entry.size, elfInfo = ElfInfo())
        )
      }
    }.getOrElse {
      if (it is CancellationException) throw it
      onIncomplete()
      return emptyList()
    }
    checkCancelled()
    val abi = runCatching { getAbi(packageInfo, abiSet = abiSet) }.getOrElse {
      if (it is CancellationException) throw it
      onIncomplete()
      return emptyList()
    }
    if (abi == ERROR || abi == NO_LIBS || abi == OVERLAY) return emptyList()
    val abiName = ABI_STRING_MAP[abi % MULTI_ARCH]
    return libraries[abiName].orEmpty()
  }

  internal fun parseNativeDirElfInfo(file: File, parseElf: Boolean, checkCancelled: () -> Unit = {}): ElfInfo {
    checkCancelled()
    if (!parseElf) {
      return ElfInfo()
    }
    return runCatching {
      ElfParser(file, checkCancelled).use { parser ->
        parser.parseHeader()
        ElfInfo(parser.getEType(), parser.getMinPageSize())
      }
    }.getOrElse {
      if (it is CancellationException) throw it
      ElfInfo(ET_NOT_ELF, -1)
    }
  }

  /** Name-only queries need all ABI groups, not ELF headers or presentation metadata. */
  internal fun sourceLibraryNames(
    info: PackageInfo,
    abi: Int,
    checkCancelled: () -> Unit
  ): Map<String, List<String>> {
    if (abi == ERROR || abi == NO_LIBS || abi == OVERLAY) return emptyMap()
    return getSourceLibs(info, parseElf = false, checkCancelled = checkCancelled)
      .mapValues { (_, libraries) -> libraries.map { it.name } }
  }

  /**
   * Get native libraries of an app from source path
   * @param packageInfo PackageInfo
   * @param specifiedAbi Specify an ABI
   * @param includeNativeLibsDir Whether include libs from native libs directory
   * @return List of LibStringItem
   */
  fun getSourceLibs(
    packageInfo: PackageInfo,
    specifiedAbi: Int? = null,
    includeNativeLibsDir: Boolean = true,
    parseElf: Boolean,
    parseElfForAbi: Int? = null,
    splitPaths: List<String>? = null,
    onStoredEntries: ((File, Map<String, Long>) -> Unit)? = null,
    onIncomplete: () -> Unit = {},
    checkCancelled: () -> Unit = {}
  ): Map<String, List<LibStringItem>> {
    if (specifiedAbi == ERROR || specifiedAbi == NO_LIBS || specifiedAbi == OVERLAY) return emptyMap()
    val sourceDir = packageInfo.applicationInfo?.sourceDir ?: return emptyMap()
    val file = File(sourceDir)
    val map = getApkFileLibs(file, specifiedAbi, parseElf, parseElfForAbi, checkCancelled, onIncomplete, onStoredEntries).toMutableMap()
    for ((abi, libs) in getSplitLibs(packageInfo, specifiedAbi, parseElf, parseElfForAbi, splitPaths, checkCancelled, onIncomplete, onStoredEntries)) {
      map.getOrPut(abi) { mutableListOf() }.addAll(libs)
    }
    if (map.isEmpty() && includeNativeLibsDir) {
      checkCancelled()
      // The selected APKs were exhausted. Only the extracted directory can add
      // libraries now; probing the APKs again could reintroduce rejected splits.
      val abi = specifiedAbi ?: run {
        val directory = packageInfo.applicationInfo?.nativeLibraryDir ?: return emptyMap()
        if (!File(directory).exists()) return emptyMap()
        val abis = getAbiListByNativeDir(directory)
        if (abis.isEmpty()) return emptyMap()
        getAbi(packageInfo, abiSet = abis)
      }
      val name = ABI_STRING_MAP[abi % MULTI_ARCH] ?: return emptyMap()
      val shouldParseNativeDir = parseElf || parseElfForAbi?.let { it % MULTI_ARCH == abi % MULTI_ARCH } == true
      val libs = extractedNativeLibs(packageInfo, shouldParseNativeDir, onIncomplete, checkCancelled)
      if (libs.isNotEmpty()) return mapOf(name to libs)
    }
    return map
  }

  /**
   * Get native libraries of an app from split apk
   * @param packageInfo PackageInfo
   * @return List of LibStringItem
   */
  private fun getSplitLibs(
    packageInfo: PackageInfo,
    specifiedAbi: Int? = null,
    parseElf: Boolean,
    parseElfForAbi: Int? = null,
    splitPaths: List<String>?,
    checkCancelled: () -> Unit = {},
    onIncomplete: () -> Unit = {},
    onStoredEntries: ((File, Map<String, Long>) -> Unit)? = null
  ): Map<String, MutableList<LibStringItem>> {
    val splitList = splitPaths ?: installedSplits(packageInfo, checkCancelled, onIncomplete)
    if (splitList.isEmpty()) {
      return emptyMap()
    }

    val map = mutableMapOf<String, MutableList<LibStringItem>>()
    splitList.forEach { split ->
      checkCancelled()
      val splitMap = getApkFileLibs(
        file = File(split),
        specifiedAbi = specifiedAbi,
        parseElf = parseElf,
        parseElfForAbi = parseElfForAbi,
        checkCancelled = checkCancelled,
        onIncomplete = onIncomplete,
        onStoredEntries = onStoredEntries
      )
      for ((key, newList) in splitMap) {
        map.merge(key, newList) { existingList, _ ->
          existingList.apply { addAll(newList) }
        }
      }
    }

    return map
  }

  private const val ENABLE_GET_APK_FILE_LIBS_LOG = true

  private const val APK_ENTRY_SEPARATOR = '/'

  private const val TRACE_APK_LIBS_DATA_OFFSET = "LC PackageUtils apkLibsDataOffset"

  private const val TRACE_APK_LIBS_MATCH_ENTRIES = "LC PackageUtils apkLibsMatchEntries"

  private const val TRACE_APK_LIBS_OPEN_ZIP = "LC PackageUtils apkLibsOpenZip"

  private const val TRACE_APK_LIBS_PARSE_ELF = "LC PackageUtils apkLibsParseElf"

  private fun getApkFileLibs(
    file: File,
    specifiedAbi: Int? = null,
    parseElf: Boolean,
    parseElfForAbi: Int? = null,
    checkCancelled: () -> Unit = {},
    onIncomplete: () -> Unit = {},
    onStoredEntries: ((File, Map<String, Long>) -> Unit)? = null
  ): Map<String, MutableList<LibStringItem>> {
    checkCancelled()
    if (file.exists().not() || file.canRead().not()) {
      onIncomplete()
      return emptyMap()
    }
    if (!parseElf && parseElfForAbi == null) {
      return getApkFileLibsWithoutParsingElf(file, specifiedAbi, checkCancelled, onIncomplete)
    }

    val libDir = "lib"
    val assetsDir = "assets"
    val sourceDir = specifiedAbi?.let {
      libDir + File.separator + ABI_STRING_MAP[it % MULTI_ARCH] + File.separator
    }
    val parseElfSourceDir = parseElfForAbi?.let {
      libDir + File.separator + ABI_STRING_MAP[it % MULTI_ARCH] + File.separator
    }
    val map = mutableMapOf<String, MutableList<LibStringItem>>()
    val timeRecorder = TimeRecorder()

    if (ENABLE_GET_APK_FILE_LIBS_LOG) timeRecorder.start()
    runCatching {
      traceSection(TRACE_APK_LIBS_OPEN_ZIP) { ZipFileCompat(file) }.use { zipFile ->
        val nativeEntries = collectNativeZipEntries(
          zipFile = zipFile,
          sourceDir = sourceDir,
          parseElf = parseElf,
          parseElfSourceDir = parseElfSourceDir,
          checkCancelled = checkCancelled
        )
        val storedEntryOffsets by lazy {
          loadStoredEntryOffsets(file, nativeEntries.storedEntryNames, checkCancelled).also { onStoredEntries?.invoke(file, it) }
        }
        nativeEntries.entries.forEach { entry ->
          checkCancelled()
          val entryName = entry.name
          val dir = getApkLibEntryDir(entryName, libDir, assetsDir) ?: return@forEach
          val shouldParseElf = parseElf || parseElfSourceDir?.let { entryName.startsWith(it) } == true

          val currentEntryZipAlignment = if (shouldParseElf && entry.method == ZipEntry.STORED) {
            getZipAlignment(storedEntryOffsets[entryName] ?: -1L)
          } else {
            -1
          }
          val elfInfo = if (shouldParseElf) {
            traceSection(TRACE_APK_LIBS_PARSE_ELF) {
              runCatching {
                ElfParser(zipFile.getInputStream(entry), checkCancelled).use { parser ->
                  parser.parseHeader()
                  ElfInfo(
                    parser.getEType(),
                    parser.getMinPageSize(),
                    zipAlignment = currentEntryZipAlignment
                  )
                }
              }.getOrElse {
                if (it is CancellationException) throw it
                ElfInfo(
                  ET_NOT_ELF,
                  -1,
                  zipAlignment = currentEntryZipAlignment
                )
              }
            }
          } else {
            ElfInfo()
          }

          val item = LibStringItem(
            name = getApkLibEntryFileName(entryName),
            size = entry.size,
            elfInfo = elfInfo,
            source = entryName,
            process = file.name
          )
          map.getOrPut(dir) { mutableListOf() }.add(item)
        }
      }
    }.getOrElse { e ->
      when (e) {
        is OutOfMemoryError -> {
          logApkFileLibsFailure(file, parseElf = true, e)
          onIncomplete()
          return emptyMap()
        }

        is CancellationException -> {
          throw e
        }

        is Exception -> {
          logApkFileLibsFailure(file, parseElf = true, e)
          onIncomplete()
          return getApkFileLibsWithoutParsingElf(file, specifiedAbi, checkCancelled, onIncomplete)
        }

        else -> throw e
      }
    }
    if (ENABLE_GET_APK_FILE_LIBS_LOG) {
      timeRecorder.end()
      Timber.d("${file.absolutePath} Check zipFile cost: $timeRecorder")
    }
    return map
  }

  private fun collectNativeZipEntries(
    zipFile: IZipFile,
    sourceDir: String?,
    parseElf: Boolean,
    parseElfSourceDir: String?,
    checkCancelled: () -> Unit
  ): NativeZipEntries {
    return traceSection(TRACE_APK_LIBS_MATCH_ENTRIES) {
      val entries = mutableListOf<ZipEntry>()
      val storedEntryNames = mutableSetOf<String>()
      val zipEntries = zipFile.getZipEntries()
      while (zipEntries.hasMoreElements()) {
        checkCancelled()
        val entry = zipEntries.nextElement()
        val entryName = entry.name
        if (
          !entry.isDirectory &&
          entryName.endsWith(".so") &&
          (sourceDir == null || entryName.startsWith(sourceDir))
        ) {
          entries.add(entry)
          val shouldParseElf = parseElf || parseElfSourceDir?.let { entryName.startsWith(it) } == true
          if (shouldParseElf && entry.method == ZipEntry.STORED) {
            storedEntryNames.add(entryName)
          }
        }
      }
      NativeZipEntries(entries, storedEntryNames)
    }
  }

  private fun getZipAlignment(offset: Long): Long {
    if (offset <= 0L) {
      return -1
    }
    return java.lang.Long.lowestOneBit(offset)
  }

  private fun loadStoredEntryOffsets(file: File, entryNames: Set<String>, checkCancelled: () -> Unit): Map<String, Long> {
    return traceSection(TRACE_APK_LIBS_DATA_OFFSET) {
      ZipDataOffsetReader.read(file, entryNames, checkCancelled).also { offsets ->
        check(offsets.keys.containsAll(entryNames)) {
          "ZIP data offsets are incomplete for ${file.absolutePath}"
        }
      }
    }
  }

  private fun getApkFileLibsWithoutParsingElf(
    file: File,
    specifiedAbi: Int? = null,
    checkCancelled: () -> Unit = {},
    onIncomplete: () -> Unit = {}
  ): Map<String, MutableList<LibStringItem>> {
    checkCancelled()
    if (file.exists().not()) {
      onIncomplete()
      return emptyMap()
    }
    val libDir = "lib"
    val assetsDir = "assets"
    val sourceDir = specifiedAbi?.let { libDir + File.separator + ABI_STRING_MAP[it % MULTI_ARCH] }
    val map = mutableMapOf<String, MutableList<LibStringItem>>()

    runCatching {
      ZipFileCompat(file).use { zipFile ->
        zipFile.getZipEntries()
          .asSequence()
          .filter {
            checkCancelled()
            it.isDirectory.not() && it.name.endsWith(".so") && (sourceDir == null || it.name.startsWith(sourceDir))
          }
          .forEach { entry ->
            val entryName = entry.name
            val dir = getApkLibEntryDir(entryName, libDir, assetsDir) ?: return@forEach
            val item = LibStringItem(
              name = getApkLibEntryFileName(entryName),
              size = entry.size,
              elfInfo = ElfInfo()
            )
            map.getOrPut(dir) { mutableListOf() }.add(item)
          }
      }
    }.getOrElse { e ->
      when (e) {
        is OutOfMemoryError -> {
          logApkFileLibsFailure(file, parseElf = false, e)
          onIncomplete()
          return emptyMap()
        }

        is CancellationException -> {
          throw e
        }

        is Exception -> {
          logApkFileLibsFailure(file, parseElf = false, e)
          onIncomplete()
          return emptyMap()
        }

        else -> throw e
      }
    }

    return map
  }

  private fun getApkLibEntryDir(
    entryName: String,
    libDir: String,
    assetsDir: String
  ): String? {
    val firstSeparator = entryName.indexOf(APK_ENTRY_SEPARATOR)
    val firstSegment = if (firstSeparator >= 0) {
      entryName.substring(0, firstSeparator)
    } else {
      entryName
    }

    return when (firstSegment) {
      assetsDir -> assetsDir

      libDir -> {
        val secondSeparator = entryName.indexOf(APK_ENTRY_SEPARATOR, firstSeparator + 1)
        val secondSegment = if (secondSeparator >= 0) {
          entryName.substring(firstSeparator + 1, secondSeparator)
        } else {
          entryName.substring(firstSeparator + 1)
        }
        secondSegment.takeIf { STRING_ABI_MAP.containsKey(it) }
      }

      else -> null
    }
  }

  private fun getApkLibEntryFileName(entryName: String): String {
    val lastSeparator = entryName.lastIndexOf(APK_ENTRY_SEPARATOR)
    return if (lastSeparator >= 0) {
      entryName.substring(lastSeparator + 1)
    } else {
      entryName
    }
  }

  private fun logApkFileLibsFailure(file: File, parseElf: Boolean, throwable: Throwable) {
    Timber.w(throwable, "Failed to parse native libs from ${file.absolutePath}, parseElf=$parseElf")
  }

  /**
   * Get ABIs set of an app
   * @param file Application file
   * @param packageInfo PackageInfo
   * @param isApk Whether is an APK file
   * @param ignoreArch Ignore arch so you can get all ABIs
   * @return ABI type
   */
  fun getAbiSet(
    file: File,
    packageInfo: PackageInfo,
    isApk: Boolean = false,
    ignoreArch: Boolean = false,
    archiveSplits: List<String>? = null,
    selectionComplete: Boolean = true,
    checkCancelled: () -> Unit = {}
  ): Set<Int> {
    return scanAbiSet(file, packageInfo, isApk, ignoreArch, checkCancelled, archiveSplits = archiveSplits, selectionComplete = selectionComplete)
  }

  // Only recover siblings for a frozen installation. An explicit selection,
  // including an empty one, is authoritative for both ABI and library reads.
  private fun installedSplits(
    info: PackageInfo,
    checkCancelled: () -> Unit = {},
    onIncomplete: () -> Unit = {}
  ): List<String> {
    val app = info.applicationInfo ?: return emptyList()
    if (!FreezeUtils.isAppFrozen(app)) return app.splitSourceDirs.orEmpty().asList()
    val members = AnalysisSource.Installed(info).resolveApks(checkCancelled)
    if (!members.complete) onIncomplete()
    return members.splits
  }

  private fun scanAbiSet(
    file: File,
    packageInfo: PackageInfo,
    isApk: Boolean,
    ignoreArch: Boolean,
    checkCancelled: () -> Unit = {},
    indexedBase: List<ZipEntry>? = null,
    archiveSplits: List<String>? = null,
    indexedSplits: Map<String, List<ZipEntry>> = emptyMap(),
    selectionComplete: Boolean = true,
    onIncomplete: () -> Unit = {},
    onNativeEntry: ((ZipEntry, String) -> Unit)? = null
  ): Set<Int> {
    checkCancelled()
    val abiSet = mutableSetOf<Int>()
    var complete = selectionComplete
    fun incomplete() {
      complete = false
      onIncomplete()
    }

    if (!file.exists()) {
      incomplete()
      return setOf(ERROR)
    }

    if (packageInfo.isOverlay()) {
      abiSet.add(OVERLAY)
      return abiSet
    }

    fun scanEntries(entries: Sequence<ZipEntry>) {
      for (entry in entries) {
        checkCancelled()
        val name = entry.name
        if (!name.startsWith("lib/") || !name.endsWith(".so")) continue
        val abiName = name.substringAfter('/').substringBefore('/')
        val abi = STRING_ABI_MAP[abiName] ?: continue
        if (ignoreArch || abiName in Build.SUPPORTED_ABIS) {
          onNativeEntry?.invoke(entry, abiName)
          abiSet.add(abi)
        }
      }
    }

    fun scanArchive(archive: File) {
      ZipFileCompat(archive).use { scanEntries(it.getZipEntries().asSequence()) }
    }

    return runCatching {
      if (indexedBase == null) scanArchive(file) else scanEntries(indexedBase.asSequence())
      // The collector observes the same entries as ABI discovery; its presence
      // must never change which archives participate in ABI selection.
      val paths = when {
        archiveSplits != null -> archiveSplits
        isApk -> packageInfo.applicationInfo?.splitSourceDirs.orEmpty().asList()
        else -> installedSplits(packageInfo, checkCancelled, ::incomplete)
      }
      for (path in paths) {
        checkCancelled()
        runCatching {
          val indexed = indexedSplits[path]
          if (indexed == null) scanArchive(File(path)) else scanEntries(indexed.asSequence())
        }.getOrElse { e ->
          if (e !is Exception || e is CancellationException) throw e
          incomplete()
          Timber.w(e, "Failed to scan split ABI: $path")
        }
      }
      if (!isApk && abiSet.isEmpty()) {
        val directory = packageInfo.applicationInfo?.nativeLibraryDir
        if (directory != null && File(directory).exists()) abiSet.addAll(getAbiListByNativeDir(directory))
      }
      // A failed split cannot disprove libraries in that split or erase valid siblings.
      if (abiSet.isEmpty()) abiSet.add(if (complete) NO_LIBS else ERROR)
      abiSet
    }.getOrElse {
      if (it is CancellationException) throw it
      incomplete()
      Timber.w(it, "Failed to scan ABI set from ${file.absolutePath}")
      setOf(ERROR)
    }
  }

  /**
   * Get ABI type of an app from native path
   * @param nativePath Native path of the app
   * @return ABI type
   */
  private fun getAbiListByNativeDir(nativePath: String): MutableSet<Int> {
    val file = File(nativePath.substring(0, nativePath.lastIndexOf(File.separator)))
    return file.listFiles()
      ?.asSequence()
      ?.filter { it.isDirectory }
      ?.mapNotNullTo(mutableSetOf()) { INSTRUCTION_SET_MAP_TO_ABI_VALUE[it.name] }
      ?: mutableSetOf()
  }

  /**
   * Get ABI type of an app
   * @param packageInfo PackageInfo
   * @return ABI type
   */
  fun getAbi(
    packageInfo: PackageInfo,
    isApk: Boolean = false,
    abiSet: Set<Int>? = null,
    checkCancelled: () -> Unit = {}
  ): Int {
    val applicationInfo: ApplicationInfo = packageInfo.applicationInfo ?: return ERROR

    if (packageInfo.isArchivedPackage()) {
      return NO_LIBS
    }

    if (packageInfo.isOverlay()) {
      return OVERLAY
    }

    if (applicationInfo.sourceDir == null) {
      Timber.e("sourceDir is null: ${packageInfo.packageName}")
      return ERROR
    }

    val file = File(applicationInfo.sourceDir)
    val realAbiSet = abiSet ?: getAbiSet(file, packageInfo, isApk, ignoreArch = true, checkCancelled = checkCancelled)

    if (!file.exists() || ERROR in realAbiSet) return ERROR
    if (NO_LIBS in realAbiSet) return NO_LIBS

    val multiArch = applicationInfo.flags and ApplicationInfo.FLAG_MULTIARCH != 0

    val primaryCpuAbi = Refine.unsafeCast<ApplicationInfoHidden>(applicationInfo).primaryCpuAbi
    var abi = STRING_ABI_MAP[primaryCpuAbi]?.takeIf { !isApk || it in realAbiSet } ?: let {
      val use32bitAbi = applicationInfo.isUse32BitAbi()
      val supportedAbiSet = realAbiSet.filter { abi ->
        Build.SUPPORTED_ABIS.contains(ABI_STRING_MAP[abi])
      }.toMutableSet()
      if (use32bitAbi) {
        supportedAbiSet.removeAll(ABI_64_BIT)
      }
      // An archive can be inspected even when this device cannot run it.
      if (isApk && supportedAbiSet.isEmpty()) {
        supportedAbiSet.addAll(realAbiSet)
        if (use32bitAbi && supportedAbiSet.any { it in ABI_32_BIT }) supportedAbiSet.removeAll(ABI_64_BIT)
      }
      when {
        supportedAbiSet.contains(ARMV8) -> ARMV8
        supportedAbiSet.contains(ARMV7) -> ARMV7
        supportedAbiSet.contains(ARMV5) -> ARMV5
        supportedAbiSet.contains(X86_64) -> X86_64
        supportedAbiSet.contains(X86) -> X86
        supportedAbiSet.contains(MIPS64) -> MIPS64
        supportedAbiSet.contains(MIPS) -> MIPS
        supportedAbiSet.contains(RISCV64) -> RISCV64
        supportedAbiSet.contains(RISCV32) -> RISCV32
        else -> ERROR
      }
    }

    if (multiArch && abi != ERROR) {
      abi += MULTI_ARCH
    }
    return abi
  }

  fun isAbi64Bit(abi: Int): Boolean {
    if (abi == NO_LIBS) {
      return Process.is64Bit()
    }
    return abi in ABI_64_BIT
  }

  fun hasNoNativeLibs(abi: Int): Boolean {
    return abi == OVERLAY || (abi % MULTI_ARCH) == NO_LIBS
  }

  /**
   * Check if an app is using 32-bit ABI
   * @return True if is using 32-bit ABI
   */
  fun ApplicationInfo.isUse32BitAbi(): Boolean {
    return runCatching {
      val demands = ManifestReader.getManifestProperties(
        File(sourceDir),
        arrayOf("use32bitAbi")
      )
      demands["use32bitAbi"] as? Boolean == true
    }.getOrElse { false }
  }

  val INSTRUCTION_SET_MAP_TO_ABI_VALUE = mapOf(
    "arm64" to ARMV8,
    "arm" to ARMV7,
    "x86_64" to X86_64,
    "x86" to X86,
    "mips64" to MIPS64,
    "mips" to MIPS,
    "riscv64" to RISCV64,
    "riscv32" to RISCV32
  )

  val ABI_VALUE_TO_INSTRUCTION_SET_MAP = INSTRUCTION_SET_MAP_TO_ABI_VALUE.entries.associate { (k, v) -> v to k }

  val ABI_64_BIT = setOf(ARMV8, X86_64, MIPS64, RISCV64)

  val ABI_32_BIT = setOf(ARMV5, ARMV7, X86, MIPS, RISCV32)

  val STRING_ABI_MAP = mapOf(
    ARMV8_STRING_UNDERLINE to ARMV8,
    ARMV8_STRING to ARMV8,
    ARMV7_STRING_UNDERLINE to ARMV7,
    ARMV7_STRING to ARMV7,
    ARMV5_STRING to ARMV5,
    X86_64_STRING to X86_64,
    X86_STRING to X86,
    MIPS64_STRING to MIPS64,
    MIPS_STRING to MIPS,
    RISCV64_STRING to RISCV64,
    RISCV_STRING to RISCV32
  )

  val ABI_STRING_MAP = STRING_ABI_MAP.entries.associate { (k, v) -> v to k }

  const val PAGE_SIZE_16_KB = 0x4000

  /**
   *
   * An app is considered to be 16KB-aligned only if:
   * - There's at least one native library present
   * - All native libraries have page sizes that are multiples of 16 KB
   * - None of the native libraries are uncompressed and not 16 KB-aligned
   * @see <a href="https://cs.android.com/android-studio/platform/tools/base/+/mirror-goog-studio-main:sdk-common/src/main/java/com/android/ide/common/pagealign/PageAlignUtils.kt">Ref</a>
   *
   */
  fun PackageInfo.is16KBAligned(libs: List<LibStringItem>? = null, isApk: Boolean = false): Boolean {
    val sourceDir = applicationInfo?.sourceDir ?: return false

    val file = File(sourceDir)
    if (file.exists().not()) {
      return false
    }

    val nativeLibs = (
      libs ?: run {
        val abi = NativeLibraryAnalyzer.getAbi(this, isApk = isApk)
        val abiString = ABI_STRING_MAP[abi % MULTI_ARCH]
        NativeLibraryAnalyzer.getSourceLibs(
          packageInfo = this,
          specifiedAbi = abi,
          parseElf = true
        )[abiString] ?: emptyList()
      }
      ).filter { it.elfInfo.pageSize > 0 }

    return nativeLibs.isNotEmpty() &&
      nativeLibs.all {
        it.elfInfo.pageSize % PAGE_SIZE_16_KB == 0 &&
          (it.elfInfo.zipAlignment <= 0L || it.elfInfo.zipAlignment >= PAGE_SIZE_16_KB)
      }
  }

  /**
   * Check if an app is 16 kb backcompat
   * @return True if is 16 kb backcompat
   * https://source.android.com/docs/core/architecture/16kb-page-size/16kb-backcompat-option
   */
  fun PackageInfo.isPageSizeCompat(openedZip: IZipFile? = null): Boolean {
    return runCatching {
      val demands = if (openedZip != null) {
        val entry = openedZip.getEntry("AndroidManifest.xml") ?: return@runCatching false
        val bytes = openedZip.getInputStream(entry).use { ManifestReader.getBytesFromInputStream(it, entry.size) }
          ?: return@runCatching false
        ManifestReader.getManifestProperties(bytes, arrayOf("pageSizeCompat"))
      } else {
        ManifestReader.getManifestProperties(
          File(applicationInfo!!.sourceDir),
          arrayOf("pageSizeCompat")
        )
      }
      demands["pageSizeCompat"] as? String == "enabled"
    }.getOrElse { false }
  }
}
