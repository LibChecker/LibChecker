package com.absinthe.libchecker.utils.dex

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import com.absinthe.libchecker.utils.toJson
import com.squareup.moshi.JsonClass
import java.io.File
import java.util.zip.ZipEntry

@JsonClass(generateAdapter = true)
data class DexEntryInfo(
  val name: String,
  val size: Long,
  val classCount: Int,
  val crc32: Long
)

@JsonClass(generateAdapter = true)
data class ResourceEntryInfo(
  val name: String,
  val size: Long,
  val crc32: Long
)

object DexStatsCollector {

  internal data class DexSource(
    val name: String,
    val path: String,
    val installed: Boolean = false
  )

  data class DexStats(
    val entries: List<DexEntryInfo>,
    val resourceEntries: List<ResourceEntryInfo>,
    val isDexComplete: Boolean,
    val isResourceComplete: Boolean,
    val limitExceeded: Boolean = false
  ) {
    val resourcesSize: Long
      get() = resourceEntries.sumOf(ResourceEntryInfo::size)
  }

  fun collect(applicationInfo: ApplicationInfo): DexStats {
    val sourceDir = applicationInfo.sourceDir ?: return INCOMPLETE_STATS
    return collect(sourceDir, applicationInfo.splitSourceDirs.orEmpty())
  }

  fun collect(packageInfo: PackageInfo): DexStats = collect(packageInfo, null)

  internal fun collect(packageInfo: PackageInfo, nativeEntries: MutableMap<String, List<ZipEntry>>?): DexStats = collect(packageInfo, nativeEntries, installed = false)

  internal fun collectInstalled(packageInfo: PackageInfo, nativeEntries: MutableMap<String, List<ZipEntry>>): DexStats = collect(packageInfo, nativeEntries, installed = true)

  private fun collect(packageInfo: PackageInfo, nativeEntries: MutableMap<String, List<ZipEntry>>?, installed: Boolean): DexStats {
    val applicationInfo = packageInfo.applicationInfo ?: return INCOMPLETE_STATS
    val sourceDir = applicationInfo.sourceDir ?: return INCOMPLETE_STATS
    val splitSourceDirs = PackageUtils.getSplitsSourceDir(packageInfo).orEmpty()
    val declaredSplitNames: Array<out String>? = packageInfo.splitNames
    val splitNames = declaredSplitNames?.takeIf { it.size == splitSourceDirs.size }
    return collect(sourceDir, splitSourceDirs, splitNames, nativeEntries, installed)
  }

  internal fun collect(
    sourceDir: String,
    splitSourceDirs: Array<out String>,
    splitNames: Array<out String>? = null,
    nativeEntries: MutableMap<String, List<ZipEntry>>? = null,
    installed: Boolean = false
  ): DexStats {
    val sources = buildList {
      add(DexSource(BASE_SOURCE_NAME, sourceDir, installed))
      splitSourceDirs.forEachIndexed { index, path ->
        val fileName = splitNames?.getOrNull(index)
          ?.ifBlank { null }
          ?: File(path).nameWithoutExtension
            .ifBlank { (index + 1).toString() }
        add(DexSource("$SPLIT_SOURCE_PREFIX$fileName", path, installed))
      }
    }
    return collect(sources, nativeEntries)
  }

  fun collect(sourceDir: String): DexStats {
    return collect(listOf(DexSource(BASE_SOURCE_NAME, sourceDir)))
  }

  internal fun collect(sources: List<DexSource>, nativeEntries: MutableMap<String, List<ZipEntry>>? = null): DexStats {
    return runCatching {
      if (sources.size > MAX_SOURCE_COUNT) return INCOMPLETE_STATS.copy(limitExceeded = true)
      require(sources.distinctBy(DexSource::name).size == sources.size)
      var remainingDexEntries = MAX_DEX_ENTRY_COUNT
      var remainingLibraries = if (nativeEntries == null) 0 else InstalledApkDirectory.MAX_INDEXED_LIBRARIES
      var index = nativeEntries
      val sourceStats = sources.map { source ->
        readSourceStats(source, remainingDexEntries, index, remainingLibraries).also { stats ->
          index?.let { collected ->
            val entries = collected[source.path]
            if (entries == null) {
              collected.clear()
              index = null
              remainingLibraries = 0
            } else {
              remainingLibraries -= entries.size
            }
          }
          remainingDexEntries -= stats.dexEntries?.size ?: 0
        }
      }
      val collectedEntries = sourceStats.flatMap { it.dexEntries.orEmpty() }.sortedBy(DexEntryInfo::name)
      val resourceEntries = sourceStats
        .flatMap { it.resourceEntries.orEmpty() }
        .sortedBy(ResourceEntryInfo::name)
      // A limit in one projection must not discard the other projection.
      val dexLimit = exceedsDexBudget(collectedEntries) || !fitsStoredJson(collectedEntries, DexEntryInfo::name)
      val resourceLimit = exceedsResourceBudget(resourceEntries) || !fitsStoredJson(resourceEntries, ResourceEntryInfo::name)
      val isDexComplete = !dexLimit && sourceStats.all { it.dexEntries != null } && validDexEntries(collectedEntries)
      val isResourceComplete = !resourceLimit && sourceStats.all { it.resourceEntries != null } && validResourceEntries(resourceEntries)

      DexStats(
        entries = if (isDexComplete) collectedEntries else emptyList(),
        resourceEntries = if (isResourceComplete) resourceEntries else emptyList(),
        isDexComplete = isDexComplete,
        isResourceComplete = isResourceComplete,
        limitExceeded = dexLimit || resourceLimit || sourceStats.any { it.limitExceeded }
      )
    }.getOrElseRecoverable { INCOMPLETE_STATS }
  }

  // Each validated entry has at most three numeric fields (10 digits each). The keys,
  // punctuation and numbers fit in 96 characters; JSON escapes use at most six per UTF-16 unit.
  // Fall back to the exact legacy size check only when the upper bound crosses the limit.
  private inline fun <T> fitsStoredJson(entries: List<T>, name: (T) -> String): Boolean {
    val upperBound = 2L + entries.sumOf { 96L + 6L * name(it).length }
    return upperBound <= MAX_STORED_STATS_JSON_LENGTH || entries.toJson().orEmpty().length <= MAX_STORED_STATS_JSON_LENGTH
  }

  internal fun isValidStoredDexStats(entries: List<DexEntryInfo>): Boolean = !exceedsDexBudget(entries) && validDexEntries(entries)

  private fun exceedsDexBudget(entries: List<DexEntryInfo>): Boolean = entries.size > MAX_DEX_ENTRY_COUNT ||
    entries.any { it.name.length > MAX_ENTRY_NAME_LENGTH || it.size > MAX_DEX_ENTRY_SIZE } ||
    entries.sumOf(DexEntryInfo::size) > MAX_TOTAL_DEX_SIZE

  private fun validDexEntries(entries: List<DexEntryInfo>): Boolean = entries.distinctBy(DexEntryInfo::name).size == entries.size &&
    entries.all { it.name.matches(STORED_DEX_ENTRY_REGEX) && it.size >= 0 && it.classCount >= 0 && it.crc32 in 0..MAX_CRC32 }

  internal fun isValidStoredResourceStats(
    entries: List<ResourceEntryInfo>,
    resourcesSize: Long
  ): Boolean {
    return !exceedsResourceBudget(entries) && validResourceEntries(entries) && entries.sumOf(ResourceEntryInfo::size) == resourcesSize
  }

  private fun exceedsResourceBudget(entries: List<ResourceEntryInfo>): Boolean = entries.size > MAX_SOURCE_COUNT ||
    entries.any { it.name.length > MAX_ENTRY_NAME_LENGTH || it.size > MAX_RESOURCES_SIZE } ||
    entries.sumOf(ResourceEntryInfo::size) > MAX_TOTAL_RESOURCES_SIZE

  private fun validResourceEntries(entries: List<ResourceEntryInfo>): Boolean = entries.distinctBy(ResourceEntryInfo::name).size == entries.size &&
    entries.all { it.name.matches(STORED_RESOURCE_ENTRY_REGEX) && it.size >= 0 && it.crc32 in 0..MAX_CRC32 }

  private fun readSourceStats(
    source: DexSource,
    remainingDexEntries: Int,
    nativeEntries: MutableMap<String, List<ZipEntry>>?,
    nativeBudget: Int
  ): SourceStats {
    if (source.installed) {
      InstalledApkDirectory.read(source, remainingDexEntries, nativeBudget)?.let { stats ->
        stats.libraries?.let { nativeEntries?.put(source.path, it) }
        return SourceStats(stats.dex, stats.resources)
      }
    }
    return runCatching {
      ZipFileCompat(File(source.path)).use { zipFile ->
        var libraries = nativeEntries?.let { mutableListOf<ZipEntry>() }
        var limitExceeded = false
        fun incomplete(error: Exception): Nothing? {
          if (error is StatsLimitExceeded) limitExceeded = true
          return null
        }
        val dexEntries = runCatching {
          zipFile.getZipEntries()
            .asSequence()
            .filter { entry ->
              if (libraries != null && entry.name.startsWith("lib/") && entry.name.endsWith(".so")) {
                if (libraries?.size == nativeBudget) libraries = null else libraries?.add(entry)
              }
              DexArchiveScanner.isDexEntryName(entry.name)
            }
            .mapIndexed { index, entry ->
              require(entry.size >= 0 && entry.crc in 0..MAX_CRC32)
              if (index >= remainingDexEntries || entry.size > MAX_DEX_ENTRY_SIZE) throw StatsLimitExceeded()
              DexEntryInfo(
                name = "${source.name}/${entry.name}",
                classCount = zipFile.getInputStream(entry).use { StreamingDexClassScanner.countClasses(it, entry.size) },
                size = entry.size,
                crc32 = entry.crc
              )
            }
            .toList()
            .also { entries ->
              require(entries.distinctBy(DexEntryInfo::name).size == entries.size)
            }
        }.getOrElseRecoverable(::incomplete)
        // Only publish an exhaustive directory listing; a failed DEX read may have stopped iteration early.
        if (dexEntries != null) libraries?.let { nativeEntries?.put(source.path, it) }
        val resourceEntries = runCatching {
          zipFile.getEntry(RESOURCES_ARSC)?.let { entry ->
            require(entry.size >= 0 && entry.crc in 0..MAX_CRC32)
            if (entry.size > MAX_RESOURCES_SIZE) throw StatsLimitExceeded()
            listOf(
              ResourceEntryInfo(
                name = "${source.name}/$RESOURCES_ARSC",
                size = entry.size,
                crc32 = entry.crc
              )
            )
          }.orEmpty()
        }.getOrElseRecoverable(::incomplete)
        SourceStats(
          dexEntries = dexEntries,
          resourceEntries = resourceEntries,
          limitExceeded = limitExceeded
        )
      }
    }.getOrElseRecoverable {
      SourceStats(
        dexEntries = null,
        resourceEntries = null
      )
    }
  }

  private class StatsLimitExceeded : Exception()

  private data class SourceStats(
    val dexEntries: List<DexEntryInfo>?,
    val resourceEntries: List<ResourceEntryInfo>?,
    val limitExceeded: Boolean = false
  )

  private const val BASE_SOURCE_NAME = "base"
  private const val SPLIT_SOURCE_PREFIX = "split:"
  private const val MAX_SOURCE_COUNT = 64
  private const val MAX_DEX_ENTRY_COUNT = 100
  internal const val MAX_DEX_ENTRY_SIZE = 128L * 1024 * 1024
  private const val MAX_TOTAL_DEX_SIZE = 512L * 1024 * 1024
  internal const val MAX_RESOURCES_SIZE = 512L * 1024 * 1024
  private const val MAX_TOTAL_RESOURCES_SIZE = MAX_SOURCE_COUNT * MAX_RESOURCES_SIZE
  private const val MAX_ENTRY_NAME_LENGTH = 256
  private const val MAX_CRC32 = 0xffffffffL
  internal const val MAX_STORED_STATS_JSON_LENGTH = 64 * 1024
  private val INCOMPLETE_STATS = DexStats(emptyList(), emptyList(), false, false)
  private val STORED_DEX_ENTRY_REGEX = Regex("^(base|split:[^/\\r\\n]+)/classes(\\d*)\\.dex$")
  private val STORED_RESOURCE_ENTRY_REGEX =
    Regex("^(base|split:[^/\\r\\n]+)/resources\\.arsc$")
  private const val RESOURCES_ARSC = "resources.arsc"
}
