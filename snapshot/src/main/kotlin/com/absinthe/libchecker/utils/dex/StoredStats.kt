package com.absinthe.libchecker.utils.dex

import com.absinthe.libchecker.domain.snapshot.SnapshotJsonLists
import com.absinthe.libchecker.domain.snapshot.model.SnapshotRecord
import com.absinthe.libchecker.protocol.Snapshot
import kotlinx.serialization.Serializable

@Serializable
data class DexEntryInfo(
  val name: String,
  val size: Long,
  val classCount: Int,
  val crc32: Long
)

@Serializable
data class ResourceEntryInfo(
  val name: String,
  val size: Long,
  val crc32: Long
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

object StoredStats {
  const val MAX_SOURCE_COUNT = 64
  const val MAX_DEX_ENTRY_COUNT = 100
  const val MAX_DEX_ENTRY_SIZE = 128L * 1024 * 1024
  private const val MAX_TOTAL_DEX_SIZE = 512L * 1024 * 1024
  const val MAX_RESOURCES_SIZE = 512L * 1024 * 1024
  private const val MAX_TOTAL_RESOURCES_SIZE = MAX_SOURCE_COUNT * MAX_RESOURCES_SIZE
  private const val MAX_ENTRY_NAME_LENGTH = 256
  const val MAX_CRC32 = 0xffffffffL
  private const val MAX_STORED_STATS_JSON_LENGTH = 64 * 1024
  private val STORED_DEX_ENTRY_REGEX = Regex("^(base|split:[^/\\r\\n]+)/classes(\\d*)\\.dex$")
  private val STORED_RESOURCE_ENTRY_REGEX =
    Regex("^(base|split:[^/\\r\\n]+)/resources\\.arsc$")

  fun collected(
    dex: List<DexEntryInfo>,
    resources: List<ResourceEntryInfo>,
    dexComplete: Boolean,
    resourcesComplete: Boolean,
    limitExceeded: Boolean
  ): DexStats {
    // A limit or a failed read in one projection must not discard the other.
    val dexLimit = exceedsDexBudget(dex) || !fitsStoredJson(dex, SnapshotJsonLists.dex, DexEntryInfo::name)
    val resourceLimit = exceedsResourceBudget(resources) || !fitsStoredJson(resources, SnapshotJsonLists.resources, ResourceEntryInfo::name)
    val validDex = !dexLimit && dexComplete && validDexEntries(dex)
    val validResources = !resourceLimit && resourcesComplete && validResourceEntries(resources)
    return DexStats(
      if (validDex) dex else emptyList(),
      if (validResources) resources else emptyList(),
      validDex,
      validResources,
      limitExceeded || dexLimit || resourceLimit
    )
  }

  internal fun validate(row: Snapshot): Snapshot {
    if (row.statsVersion != SnapshotRecord.CURRENT_STATS_VERSION) {
      return row.copy(
        dexInfo = "[]",
        resourceInfo = "[]",
        resourcesSize = 0,
        statsVersion = 0,
        dexStatsAvailable = false,
        resourceStatsAvailable = false
      )
    }
    val dex = if (row.dexStatsAvailable && row.dexInfo.length <= MAX_STORED_STATS_JSON_LENGTH) {
      SnapshotJsonLists.dex.read(row.dexInfo)?.takeIf { !exceedsDexBudget(it) && validDexEntries(it) }
    } else {
      null
    }
    val resources = if (row.resourceStatsAvailable && row.resourceInfo.length <= MAX_STORED_STATS_JSON_LENGTH) {
      SnapshotJsonLists.resources.read(row.resourceInfo)?.takeIf {
        !exceedsResourceBudget(it) && validResourceEntries(it) && it.sumOf(ResourceEntryInfo::size) == row.resourcesSize
      }
    } else {
      null
    }
    val dexJson = dex?.let(SnapshotJsonLists.dex::write).orEmpty().ifEmpty { "[]" }
    val resourceJson = resources?.let(SnapshotJsonLists.resources::write).orEmpty().ifEmpty { "[]" }
    val size = if (resources == null) 0L else row.resourcesSize
    if (row.dexStatsAvailable == (dex != null) && row.resourceStatsAvailable == (resources != null) &&
      row.resourcesSize == size && row.dexInfo == dexJson && row.resourceInfo == resourceJson
    ) {
      return row
    }
    return row.copy(
      dexInfo = dexJson,
      resourceInfo = resourceJson,
      resourcesSize = size,
      dexStatsAvailable = dex != null,
      resourceStatsAvailable = resources != null
    )
  }

  // Each validated entry has at most three numeric fields (10 digits each). The keys,
  // punctuation and numbers fit in 96 characters; JSON escapes use at most six per UTF-16 unit.
  // Fall back to the exact legacy size check only when the upper bound crosses the limit.
  private inline fun <T : Any> fitsStoredJson(entries: List<T>, codec: SnapshotJsonLists.ListCodec<T>, name: (T) -> String): Boolean {
    val upperBound = 2L + entries.sumOf { 96L + 6L * name(it).length }
    return upperBound <= MAX_STORED_STATS_JSON_LENGTH || codec.write(entries).length in 1..MAX_STORED_STATS_JSON_LENGTH
  }

  private fun exceedsDexBudget(entries: List<DexEntryInfo>): Boolean = entries.size > MAX_DEX_ENTRY_COUNT ||
    entries.any { it.name.length > MAX_ENTRY_NAME_LENGTH || it.size > MAX_DEX_ENTRY_SIZE } ||
    entries.sumOf(DexEntryInfo::size) > MAX_TOTAL_DEX_SIZE

  private fun validDexEntries(entries: List<DexEntryInfo>): Boolean = entries.distinctBy(DexEntryInfo::name).size == entries.size &&
    entries.all { it.name.matches(STORED_DEX_ENTRY_REGEX) && it.size >= 0 && it.classCount >= 0 && it.crc32 in 0..MAX_CRC32 }

  private fun exceedsResourceBudget(entries: List<ResourceEntryInfo>): Boolean = entries.size > MAX_SOURCE_COUNT ||
    entries.any { it.name.length > MAX_ENTRY_NAME_LENGTH || it.size > MAX_RESOURCES_SIZE } ||
    entries.sumOf(ResourceEntryInfo::size) > MAX_TOTAL_RESOURCES_SIZE

  private fun validResourceEntries(entries: List<ResourceEntryInfo>): Boolean = entries.distinctBy(ResourceEntryInfo::name).size == entries.size &&
    entries.all { it.name.matches(STORED_RESOURCE_ENTRY_REGEX) && it.size >= 0 && it.crc32 in 0..MAX_CRC32 }
}
