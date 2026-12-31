package com.absinthe.libchecker.domain.snapshot.comparison.model

// SQLite row IDs are 64-bit, including those imported from a legacy database.
data class SnapshotComparisonKey(
  val id: Long,
  val packageName: String,
  val versionCode: Long,
  val lastUpdatedTime: Long,
  val isArchived: Boolean,
  val packageSize: Long
)

// This is the historical comparison contract. Unlike live scans it does not
// reclassify rows solely because an APK size or archive flag changed.
fun historicalCandidates(
  keys: Map<String, SnapshotComparisonKey>,
  other: Map<String, SnapshotComparisonKey>
): Map<String, SnapshotComparisonKey> = keys.filter { (name, key) ->
  val peer = other[name]
  peer == null || key.versionCode != peer.versionCode || key.lastUpdatedTime != peer.lastUpdatedTime
}

data class LiveSnapshotCandidates(
  val baseline: Map<String, SnapshotComparisonKey>,
  val scanNames: List<String>
)

inline fun <T : Any> liveSnapshotCandidates(
  previous: Map<String, SnapshotComparisonKey>,
  installed: Map<String, T>,
  tracked: Set<String>,
  onlyPackage: String?,
  checkCancelled: () -> Unit,
  changed: (T, SnapshotComparisonKey) -> Boolean
): LiveSnapshotCandidates {
  val candidates = if (onlyPackage == null) previous else previous[onlyPackage]?.let { mapOf(onlyPackage to it) }.orEmpty()
  val baseline = candidates.filter { (name, key) ->
    checkCancelled()
    val info = installed[name]
    info == null || name in tracked || changed(info, key)
  }
  // The baseline also includes deletions. Scan additions in inventory order
  // and existing packages in baseline order, leaving removed packages out.
  val scanNames = buildList {
    if (onlyPackage == null) {
      installed.keys.filterNotTo(this, previous::containsKey)
    } else if (onlyPackage in installed && onlyPackage !in previous) {
      add(onlyPackage)
    }
    baseline.keys.filterTo(this, installed::containsKey)
  }
  return LiveSnapshotCandidates(baseline, scanNames)
}
