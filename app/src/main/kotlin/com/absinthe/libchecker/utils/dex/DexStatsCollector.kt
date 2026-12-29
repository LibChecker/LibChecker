package com.absinthe.libchecker.utils.dex

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.buildmetadata.isDexEntryName
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.dex.StoredStats.MAX_CRC32
import com.absinthe.libchecker.utils.dex.StoredStats.MAX_DEX_ENTRY_COUNT
import com.absinthe.libchecker.utils.dex.StoredStats.MAX_DEX_ENTRY_SIZE
import com.absinthe.libchecker.utils.dex.StoredStats.MAX_RESOURCES_SIZE
import com.absinthe.libchecker.utils.dex.StoredStats.MAX_SOURCE_COUNT
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.io.File
import java.util.zip.ZipEntry

object DexStatsCollector {

  internal data class DexSource(
    val name: String,
    val path: String,
    val installed: Boolean = false
  )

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
      StoredStats.collected(
        collectedEntries,
        resourceEntries,
        dexComplete = sourceStats.all { it.dexEntries != null },
        resourcesComplete = sourceStats.all { it.resourceEntries != null },
        limitExceeded = sourceStats.any { it.limitExceeded }
      )
    }.getOrElseRecoverable { INCOMPLETE_STATS }
  }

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
              isDexEntryName(entry.name)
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
  private val INCOMPLETE_STATS = DexStats(emptyList(), emptyList(), false, false)
  private const val RESOURCES_ARSC = "resources.arsc"
}
