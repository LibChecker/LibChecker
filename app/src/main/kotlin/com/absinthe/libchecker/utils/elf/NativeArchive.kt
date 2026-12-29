package com.absinthe.libchecker.utils.elf

import com.absinthe.libchecker.annotation.ET_NOT_ELF
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.detail.action.AppElfDetail
import com.absinthe.libchecker.utils.apk.ZipDataOffsetReader
import com.absinthe.libchecker.utils.apk.matchesAscii
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import io.github.libchecker.kapk.Apk
import io.github.libchecker.kapk.ApkArchive
import io.github.libchecker.kapk.ApkEntry
import io.github.libchecker.kapk.ApkOptions
import io.github.libchecker.kapk.Elf as KapkElf
import io.github.libchecker.kapk.elf
import io.github.libchecker.kapk.openInputStream
import io.github.libchecker.kapk.tryOpen
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry

/** Borrow native records for one APK. Batch layout queries reuse the same kapk index. */
internal class NativeArchive private constructor(
  private val file: File,
  private val apk: ApkArchive?,
  private val indexForLayout: Boolean,
  private val checkCancelled: () -> Unit
) : Closeable {
  private val compatible = lazy(LazyThreadSafetyMode.NONE) { ZipFileCompat(file) }

  private class Record(val original: ApkEntry) : ZipEntry(requireNotNull(original.name)) {
    init {
      size = original.size
      if (original.isStored || original.isDeflated) method = original.method
    }
  }

  // A Unicode extra field may turn a non-library into a .so, or hide a
  // library behind another name. The platform reader decides these archives.
  private fun ApkEntry.platformName(): String {
    checkCancelled()
    val path = requireNotNull(name)
    if (flags and UTF8_FLAG == 0) {
      val raw = rawName()
      if (path.endsWith(".so") || (raw.size >= 3 && raw.matchesAscii(raw.size - 3, ".so"))) {
        require(raw.contentEquals(path.encodeToByteArray()))
      }
    }
    return path
  }

  suspend fun entries(prefix: String? = null): List<ZipEntry> {
    checkCancelled()
    fun matches(name: String) = name.endsWith(".so") && (prefix == null || name.startsWith(prefix))
    // Do not publish a partial list. In particular, a platform ZIP may resolve
    // duplicate names differently from kapk's unambiguous path lookup.
    apk?.let { archive ->
      val names = mutableSetOf<String>()
      val records = runCatching {
        // Keep the smaller selective read windows even when the shared
        // name index is needed for multiple paged ELF queries.
        if (indexForLayout) archive.entries().getOrThrow()
        archive.findEntries { entry ->
          val name = entry.platformName()
          if (!matches(name)) return@findEntries false
          require(names.add(name))
          true
        }.getOrNull()
      }.getOrElseRecoverable { null }
      if (records != null) {
        return records.map { entry ->
          checkCancelled()
          Record(entry)
        }
      }
    }
    checkCancelled()
    return compatible.value.getZipEntries().asSequence().filter {
      checkCancelled()
      matches(it.name)
    }.toList()
  }

  suspend fun offsets(stored: List<ZipEntry>): Map<String, Long> {
    checkCancelled()
    if (stored.isEmpty()) return emptyMap()
    val archive = apk
    if (archive != null) {
      val result = mutableMapOf<String, Long>()
      for (entry in stored) {
        checkCancelled()
        if (entry !is Record) break
        val offset = runCatching { archive.dataOffset(entry.original).getOrNull() }.getOrElseRecoverable { null } ?: break
        result[entry.name] = offset
      }
      if (result.size == stored.size) return result
    }
    return ZipDataOffsetReader.read(file, stored.mapTo(mutableSetOf()) { it.name }, checkCancelled)
  }

  suspend fun layout(entry: ZipEntry, zipAlignment: Long = -1): ElfInfo {
    checkCancelled()
    val archive = apk
    if (archive != null && entry is Record && entry.original.isStored) {
      // Stored ELF reads are paged. LibChecker reports minimum p_align, not
      // kapk's stricter offset/virtual-address congruence predicate.
      val elf = runCatching { archive.elf(entry.name).getOrNull() }.getOrElseRecoverable { null }
      checkCancelled()
      if (elf != null) return ElfInfo(elf.type, elf.loads.minOfOrNull { it.alignment }?.toInt() ?: -1, zipAlignment)
    }
    // Compressed libraries need only a prefix, never an entire inflated image.
    // Older/damaged ELF headers can still provide individual PT_LOAD records.
    fun read(stream: InputStream) = ElfParser(stream, checkCancelled).use { parser ->
      parser.parseHeader()
      ElfInfo(parser.getEType(), parser.getMinPageSize(), zipAlignment)
    }
    if (archive != null && entry is Record && entry.original.isDeflated) {
      runCatching { read(archive.openInputStream(entry.original)) }.getOrElseRecoverable { null }?.let { return it }
    }
    checkCancelled()
    return runCatching {
      val zip = compatible.value
      read(zip.getInputStream(if (entry is Record) requireNotNull(zip.getEntry(entry.name)) else entry))
    }.getOrElseRecoverable { ElfInfo(ET_NOT_ELF, -1, zipAlignment) }
  }

  // Only explicit detail requests materialize a complete entry. Larger inputs
  // keep the bounded stream reader and its spill-to-file behavior.
  suspend fun detail(path: String): AppElfDetail? {
    checkCancelled()
    apk?.let { archive ->
      val bytes = runCatching {
        // Null, duplicate and renamed paths all need the platform lookup.
        val entry = archive.entry(path).getOrNull() ?: return@runCatching null
        entry.platformName()
        if (entry.size <= MAX_DETAIL_BYTES) archive.readEntry(entry).getOrNull() else null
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

    private const val UTF8_FLAG = 0x800
    private const val MAX_DETAIL_BYTES = 1024 * 1024
    private val selective = ApkOptions(selective = true)
    suspend fun open(file: File, indexForLayout: Boolean, checkCancelled: () -> Unit): NativeArchive {
      checkCancelled()
      return NativeArchive(file, Apk.tryOpen(file, selective).getOrNull(), indexForLayout, checkCancelled)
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
