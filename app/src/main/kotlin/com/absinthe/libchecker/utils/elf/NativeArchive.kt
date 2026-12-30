package com.absinthe.libchecker.utils.elf

import com.absinthe.libchecker.annotation.ET_NOT_ELF
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.detail.action.AppElfDetail
import com.absinthe.libchecker.utils.apk.ZipDataOffsetReader
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import io.github.libchecker.kapk.Apk
import io.github.libchecker.kapk.ApkArchive
import io.github.libchecker.kapk.ApkEntry
import io.github.libchecker.kapk.ApkOptions
import io.github.libchecker.kapk.Elf
import io.github.libchecker.kapk.IssueKind
import io.github.libchecker.kapk.NativeLibraryScope
import io.github.libchecker.kapk.ParseResult
import io.github.libchecker.kapk.dataOffsets
import io.github.libchecker.kapk.elfLayoutEvidence
import io.github.libchecker.kapk.flatMap
import io.github.libchecker.kapk.layoutEvidence
import io.github.libchecker.kapk.nativeLibraryEntries
import io.github.libchecker.kapk.stageElf
import io.github.libchecker.kapk.tryOpen
import io.github.libchecker.kapk.withDetails
import io.github.libchecker.kapk.withElfDetails
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry

/** Keep selected records for layout reads without building a complete ZIP index. */
internal class NativeArchive private constructor(
  private val file: File,
  private val apk: ApkArchive?,
  private val checkCancelled: () -> Unit
) : Closeable {
  private val compatible = lazy(LazyThreadSafetyMode.NONE) { ZipFileCompat(file) }

  // Reuse the strict scan for subsequent detail requests. A selective lookup
  // per path otherwise re-reads the directory and exhausts the input budget.
  private var scanned: List<ApkEntry>? = null
  private var byName: Map<String, ApkEntry>? = null

  var hasPartialLayout = false
    private set

  private class Record(val original: ApkEntry) : ZipEntry(requireNotNull(original.name)) {
    init {
      size = original.size
      if (original.isStored || original.isDeflated) method = original.method
    }
  }

  suspend fun entries(prefix: String? = null): List<ZipEntry> {
    checkCancelled()
    // LC includes assets and nested library paths. Ambiguous names must use the
    // platform reader for the entire scan, including any subsequent stream opens.
    val records = scanned ?: runCatching {
      apk?.nativeLibraryEntries(NativeLibraryScope.ALL, strictNames = true)?.getOrNull()
    }.getOrElseRecoverable { null }
    checkCancelled()
    if (records != null) {
      scanned = records
      return records.mapNotNull { entry ->
        checkCancelled()
        if (prefix == null || requireNotNull(entry.name).startsWith(prefix)) Record(entry) else null
      }
    }
    return compatible.value.getZipEntries().asSequence().filter {
      checkCancelled()
      it.name.endsWith(".so") && (prefix == null || it.name.startsWith(prefix))
    }.toList()
  }

  suspend fun offsets(stored: List<ZipEntry>): Map<String, Long> {
    checkCancelled()
    if (stored.isEmpty()) return emptyMap()
    val archive = apk
    if (archive != null) {
      val offsets = runCatching {
        val entries = stored.map {
          checkCancelled()
          (it as? Record)?.original ?: return@runCatching null
        }
        archive.dataOffsets(entries).getOrNull()?.mapKeys {
          checkCancelled()
          requireNotNull(it.key.name)
        }
      }.getOrElseRecoverable { null }
      if (offsets?.size == stored.size) return offsets
    }
    return ZipDataOffsetReader.read(file, stored.mapTo(mutableSetOf()) { it.name }, checkCancelled)
  }

  suspend fun layout(entry: ZipEntry): ElfInfo {
    checkCancelled()
    val archive = apk
    val result = runCatching {
      if (archive != null && entry is Record) {
        val layout = archive.elfLayoutEvidence(entry.original)
        if (!layout.budgetExceeded()) return@runCatching layout
      }
      checkCancelled()
      val zip = compatible.value
      val selected = if (entry is Record) requireNotNull(zip.getEntry(entry.name)) else entry
      zip.getInputStream(selected).use { input ->
        Elf.layoutEvidence(input, selected.size, checkCancelled = checkCancelled)
      }
    }.getOrElseRecoverable { null }
    checkCancelled()
    return result?.toElfInfo { hasPartialLayout = true } ?: ElfInfo(ET_NOT_ELF)
  }

  suspend fun detail(path: String): AppElfDetail? {
    checkCancelled()
    val archive = apk
    if (archive != null) {
      val entry = detailEntry(archive, path)
      if (entry != null && entry.rawName().contentEquals(path.encodeToByteArray())) {
        checkCancelled()
        val result = when {
          entry.isStored || entry.size <= MAX_DETAIL_BYTES -> archive.withElfDetails(entry) { it.readAppDetail(checkCancelled) }
          entry.isDeflated -> stagedDetail(archive, entry)
          else -> null
        }
        if (result != null && !result.budgetExceeded()) return result.requireDetail()
      }
    }
    checkCancelled()
    val zip = compatible.value
    val selected = zip.getEntry(path) ?: return null
    return withTemporaryDirectory { dir ->
      zip.getInputStream(selected).use { input ->
        Elf.withDetails(
          input,
          size = selected.size.takeIf { it >= 0 },
          temporaryDirectory = dir,
          checkCancelled = checkCancelled
        ) { it.readAppDetail(checkCancelled) }.requireDetail()
      }
    }
  }

  // A scan can exhaust the archive's cumulative budget. The selected stream
  // still has its own size, input, output and memory limits.
  private fun ParseResult<*>.budgetExceeded() = this is ParseResult.Failure && issue.kind == IssueKind.BUDGET

  private suspend fun stagedDetail(archive: ApkArchive, entry: ApkEntry) = withTemporaryDirectory { dir ->
    val library = File(dir, "library")
    try {
      archive.stageElf(entry, library).flatMap {
        Elf.withDetails(library, checkCancelled = checkCancelled) { it.readAppDetail(checkCancelled) }
      }
    } finally {
      library.delete()
    }
  }

  private suspend fun detailEntry(archive: ApkArchive, path: String): ApkEntry? {
    val records = scanned ?: return runCatching { archive.entry(path).getOrNull() }.getOrElseRecoverable { null }
    val index = byName ?: records.associateBy {
      checkCancelled()
      requireNotNull(it.name)
    }.also { byName = it }
    return index[path]
  }

  private inline fun <T> withTemporaryDirectory(read: (File) -> T): T {
    val dir = Files.createTempDirectory("lc-elf").toFile()
    return try {
      read(dir)
    } finally {
      dir.delete()
    }
  }

  override fun close() {
    try {
      if (compatible.isInitialized()) compatible.value.close()
    } finally {
      apk?.close()
    }
  }

  companion object {
    fun alignment(offset: Long): Long = if (offset > 0) offset.takeLowestOneBit() else -1L

    private const val MAX_DETAIL_BYTES = 1024 * 1024
    private val selective = ApkOptions(selective = true)
    suspend fun open(file: File, options: ApkOptions = selective, checkCancelled: () -> Unit): NativeArchive {
      checkCancelled()
      return NativeArchive(file, Apk.tryOpen(file, options).getOrNull(), checkCancelled)
    }
  }
}
