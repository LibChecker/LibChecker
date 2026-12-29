package com.absinthe.libchecker.domain.app.detail.content

import android.system.Os
import android.system.OsConstants
import com.absinthe.libchecker.annotation.ET_DYN
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.detail.model.LibStringItemChip
import com.absinthe.libchecker.domain.app.detail.model.NativeSdkDetector
import com.absinthe.libchecker.domain.rules.RuleInfo
import com.absinthe.libchecker.utils.apk.ArtifactRevision
import com.absinthe.libchecker.utils.apk.ZipDataOffsetReader
import com.absinthe.libchecker.utils.elf.ElfLinkEvidence
import com.absinthe.libchecker.utils.elf.ElfSlice
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.elf.SymbolTable
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.util.zip.ZipEntry

// A single scan is restricted to the selected ABI and the exact members used to build its rows.
internal class NativeSdkScan(
  private val checkCancelled: () -> Unit,
  private val storedOffsets: (File, ArtifactRevision) -> Map<String, Long>
) {
  // Each slice is consumed synchronously. Never retain the shared read window in a descriptor.
  private val window = ByteBuffer.allocate(4096)
  private var inflateBudget = 16 * 1024 * 1024

  private class BudgetExceeded : Exception()

  class Result(val rows: List<LibStringItemChip>, val revisions: List<ArtifactRevision>, val limited: Boolean = false)

  suspend fun infer(
    source: AnalysisSource,
    tab: String,
    rows: List<LibStringItemChip>,
    revision: ArtifactRevision,
    resolveLabels: suspend () -> Map<RuleInfo, String>?,
    excluded: Set<String>
  ): Result? {
    if (source is AnalysisSource.Preview || tab !in NativeLibraryAnalyzer.STRING_ABI_MAP) return Result(rows, emptyList())
    if (rows.size > 768) return null
    val members = source.resolveApks(checkCancelled)
    // Never combine a replaced APK (possibly with new competing SDKs) with old catalog rows.
    if (!members.complete || members.revision != revision) return null
    val files = members.files.groupBy { it.name }
    val libraryNames = rows.associate { it.item.name to it.item.name }
    var remainingEdges = 32768
    val needed = mutableMapOf<String, Set<String>>()
    val signatures = mutableMapOf<String, Set<String>>()
    val tables = mutableMapOf<String, SymbolTable>()
    // Ordinary C / C++ signatures require a shared filename prefix on both sides.
    // Suffix adapters are rare, and are included only for a matching catalog product.
    val unmarked = rows.filter { it.rule == null }.map { it.item.name.removePrefix("lib").removeSuffix(".so").lowercase() }
    val matched = rows.filter { it.rule != null }.map { it.item.name.removePrefix("lib").removeSuffix(".so").lowercase() }
    val commonRoots = matched.mapTo(mutableSetOf()) { it.take(4) }.intersect(unmarked.map { it.take(4) }.toSet())
    val buffers = ElfLinkEvidence.Buffers()
    fun inspect(name: String, slice: ElfSlice, suffixes: Set<String>?) {
      if (suffixes != null) {
        val base = name.removePrefix("lib").removeSuffix(".so").lowercase()
        val jniOnly = base.take(4) !in commonRoots && suffixes.none { base.startsWith(it) || base.endsWith(it) }
        signatures[name] = tables.getValue(name).signatures(slice, checkCancelled, name, jniOnly)
      } else {
        val elf = ElfLinkEvidence(slice, buffers, checkCancelled)
        // Keep only in-app edges. Include unreadable anchors so they can still veto a match.
        val dependencies = elf.dependencies().mapNotNullTo(mutableSetOf()) { libraryNames[it] }
        remainingEdges -= dependencies.size
        if (remainingEdges < 0) throw BudgetExceeded()
        needed[name] = dependencies
        elf.symbolTable()?.let { tables[name] = it }
      }
    }
    val unique = rows.groupBy { it.item.name }.values.mapNotNull { it.singleOrNull() }
      .filter { it.item.elfInfo.elfType == ET_DYN && it.item.name.endsWith(".so") }
    val anchors = unique.filter { it.rule != null }
    if (anchors.isEmpty() || anchors.size == unique.size) return Result(rows, emptyList())
    val directory = source.info.applicationInfo?.nativeLibraryDir?.let(::File)
    val local = if (source.trustedInstallation() && directory != null &&
      NativeLibraryAnalyzer.INSTRUCTION_SET_MAP_TO_ABI_VALUE[directory.name] == NativeLibraryAnalyzer.STRING_ABI_MAP[tab] &&
      directory.isDirectory
    ) {
      // Many installs keep every ELF in the APK. Avoid a failing stat per absent file.
      // A non-listable directory may still permit direct access by name.
      val entries = directory.list()?.toHashSet()
      val candidates = buildMap {
        for (row in unique) {
          checkCancelled()
          if (entries != null && row.item.name !in entries) continue
          val file = File(directory, row.item.name)
          if (file.parentFile == directory) put(file, row.item.size)
        }
      }
      ArtifactRevision.captureMatching(source.info.lastUpdateTime, candidates).takeIf { it.isReadable }
    } else {
      null
    }
    val localNames = mutableSetOf<String>()
    local?.forEachFile { file, _ -> localNames.add(file.name) }
    val groups = unique.filter { it.item.name !in localNames && it.item.source == "lib/$tab/${it.item.name}" }
      .groupBy { it.item.process }
    val indexes = mutableMapOf<File, Map<String, Long>>()
    val revisions = listOfNotNull(members.revision, local)
    fun visit(names: Set<String>, suffixes: Set<String>?) {
      if (names.isEmpty()) return
      for ((apkName, items) in groups) {
        checkCancelled()
        val apk = apkName?.let { files[it]?.singleOrNull() } ?: continue
        val selected = items.filter { it.item.name in names }
        if (selected.isEmpty()) continue
        val offsets = indexes.getOrPut(apk) { storedOffsets(apk, members.revision) }
        val (stored, other) = selected.partition { it.item.source in offsets }
        if (stored.isNotEmpty()) {
          FileInputStream(apk).use { input ->
            for ((item) in stored) {
              checkCancelled()
              inspect(item.name, ElfSlice(input.fd, offsets.getValue(item.source!!), item.size, window), suffixes)
            }
          }
        }
        if (other.isNotEmpty()) readArchive(apk, other) { name, slice -> inspect(name, slice, suffixes) }
      }
      local?.forEachFile { file, size ->
        if (file.name !in names) return@forEachFile
        checkCancelled()
        // The revision already established a regular file. Only a descriptor is needed for pread.
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or OsConstants.O_NONBLOCK, 0)
        try {
          inspect(file.name, ElfSlice(fd, 0, size, window), suffixes)
        } finally {
          Os.close(fd)
        }
      }
    }
    val names = unique.mapTo(mutableSetOf()) { it.item.name }
    val result = try {
      visit(names, null)
      // A skipped entry can hide a competing consumer even if the candidate itself was readable.
      if (needed.keys != names) return null
      val labels = resolveLabels() ?: return null
      val suffixes = rows.mapNotNull { it.rule }.flatMap { listOfNotNull(it.label, labels[it]) }
        .map { it.lowercase() }.filter { token -> token.length >= 7 && unmarked.any { it.endsWith(token) } }.toSet()
      val detector = NativeSdkDetector(rows, labels, needed)
      detector.detect(rows, excluded, { selected ->
        visit(selected.intersect(tables.keys), suffixes)
        signatures.toMap().also { signatures.clear() }
      }, checkCancelled)
    } catch (_: BudgetExceeded) {
      // Retain only the refusal, never partial signatures. Search must not repeatedly
      // decompress the same split set when a later pass exhausts the budget.
      if (revisions.any { !it.isCurrent() }) return null
      return Result(rows, revisions, limited = true)
    }
    if (revisions.any { !it.isCurrent() }) return null
    return Result(result, revisions)
  }

  private fun readArchive(apk: File, rows: List<LibStringItemChip>, inspect: (String, ElfSlice) -> Unit) {
    ZipFileCompat(apk).use { zip ->
      val entries = rows.map { (item) -> checkNotNull(zip.getEntry(item.source!!)).also { check(it.size == item.size) } }
      // Check the entire batch before spending any of the per-scan decompression budget.
      for (entry in entries) {
        if (entry.method == ZipEntry.STORED) continue
        check(entry.size > 0)
        if (entry.size > minOf(inflateBudget, 4194304)) throw BudgetExceeded()
        inflateBudget -= entry.size.toInt()
      }
      val stored = entries.filter { it.method == ZipEntry.STORED }.mapTo(mutableSetOf()) { it.name }
      val offsets = ZipDataOffsetReader.read(apk, stored, checkCancelled)
      FileInputStream(apk).use { input ->
        for (entry in entries) {
          checkCancelled()
          val name = entry.name.substringAfterLast('/')
          if (entry.method == ZipEntry.STORED) {
            inspect(name, ElfSlice(input.fd, offsets.getValue(entry.name), entry.size, window))
          } else {
            val bytes = ByteArray(entry.size.toInt())
            zip.getInputStream(entry).use { stream ->
              var pos = 0
              while (pos < bytes.size) {
                checkCancelled()
                val n = stream.read(bytes, pos, minOf(65536, bytes.size - pos))
                check(n > 0)
                pos += n
              }
            }
            inspect(name, ElfSlice(entry.size, window) { dst, offset -> dst.put(bytes, offset.toInt(), dst.remaining()) })
          }
        }
      }
    }
  }
}
