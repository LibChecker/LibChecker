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
import io.github.libchecker.kapk.Elf as KapkElf
import io.github.libchecker.kapk.NativeLibraryScope
import io.github.libchecker.kapk.dataOffsets
import io.github.libchecker.kapk.elfLayout
import io.github.libchecker.kapk.nativeLibraryEntries
import io.github.libchecker.kapk.openInputStream
import io.github.libchecker.kapk.tryOpen
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry

/** Keep selected records for layout reads without building a complete ZIP index. */
internal class NativeArchive private constructor(
  private val file: File,
  private val apk: ApkArchive?,
  private val checkCancelled: () -> Unit
) : Closeable {
  private val compatible = lazy(LazyThreadSafetyMode.NONE) { ZipFileCompat(file) }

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
    val records = runCatching {
      apk?.nativeLibraryEntries(NativeLibraryScope.ALL, strictNames = true)?.getOrNull()
    }.getOrElseRecoverable { null }
    checkCancelled()
    if (records != null) {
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
    if (archive != null && entry is Record && entry.original.isStored) {
      val layout = runCatching { archive.elfLayout(entry.original).getOrNull() }.getOrElseRecoverable { null }
      checkCancelled()
      if (layout != null) {
        // LC displays the minimum p_align independently of file/virtual address congruence.
        return ElfInfo(layout.type, layout.minLoadAlignment?.toInt() ?: -1, layout.zipAlignment ?: -1L)
      }
    }
    // The legacy reader can still recover load segments from a damaged program table.
    fun read(stream: InputStream) = ElfParser(stream, checkCancelled).use { parser ->
      parser.parseHeader()
      ElfInfo(parser.getEType(), parser.getMinPageSize())
    }
    // Compressed SO scans already stream just the program headers.
    if (archive != null && entry is Record && entry.original.isDeflated) {
      runCatching { read(archive.openInputStream(entry.original)) }.getOrElseRecoverable { null }?.let { return it }
    }
    checkCancelled()
    return runCatching {
      val zip = compatible.value
      read(zip.getInputStream(if (entry is Record) requireNotNull(zip.getEntry(entry.name)) else entry))
    }.getOrElseRecoverable { ElfInfo(ET_NOT_ELF) }
  }

  // Only explicit detail requests materialize a complete entry. Larger inputs
  // keep the bounded stream reader and its spill-to-file behavior.
  suspend fun detail(path: String): AppElfDetail? {
    checkCancelled()
    apk?.let { archive ->
      val bytes = runCatching {
        // Null, duplicate and renamed paths all need the platform lookup.
        val entry = archive.entry(path).getOrNull() ?: return@runCatching null
        checkCancelled()
        if (entry.size > MAX_DETAIL_BYTES || !entry.rawName().contentEquals(path.encodeToByteArray())) return@runCatching null
        archive.readEntry(entry).getOrNull()
      }.getOrElseRecoverable { null }
      if (bytes != null) {
        checkCancelled()
        val elf = runCatching { KapkElf.read(bytes).getOrNull() }.getOrElseRecoverable { null }
        // The legacy reader decodes dependency names byte-for-byte, not as UTF-8.
        val needed = elf?.needed?.takeIf { names -> names.all { name -> name.all { it.code < 128 } } }
        return ElfParser(bytes, checkCancelled).readDetail(needed)
      }
    }
    checkCancelled()
    val zip = compatible.value
    val selected = zip.getEntry(path) ?: return null
    return ElfParser(zip.getInputStream(selected), checkCancelled).readDetail()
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
    suspend fun open(file: File, checkCancelled: () -> Unit): NativeArchive {
      checkCancelled()
      return NativeArchive(file, Apk.tryOpen(file, selective).getOrNull(), checkCancelled)
    }
  }
}

internal fun ElfParser.readDetail(needed: List<String>? = null): AppElfDetail = use {
  AppElfDetail(
    deps = needed ?: parseNeededDependencies(),
    entryPoints = parseEntryPoints(),
    isStripped = isSymbolTableStripped()
  )
}
