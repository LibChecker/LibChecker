package com.absinthe.libchecker.domain.snapshot.comparison.model

import com.absinthe.libchecker.domain.snapshot.model.SnapshotRecord

/** Other materialized data, such as the launcher icon, stays with the platform. */
interface PreparedSnapshotArchive {
  val snapshotItem: SnapshotRecord
}

sealed interface SnapshotComparisonPlan {

  data class TimestampRange(
    val previousTimestamp: Long,
    val currentTimestamp: Long
  ) : SnapshotComparisonPlan

  data class ArchivePair(
    val left: PreparedSnapshotArchive,
    val right: PreparedSnapshotArchive,
    val requiresDifferentPackageConfirmation: Boolean
  ) : SnapshotComparisonPlan

  data class SnapshotLists(
    val lists: SnapshotComparisonLists
  ) : SnapshotComparisonPlan
}

// Timestamp pairs always compare oldest to newest. With an archive, the selected
// sides define direction and only its package may be read from history.
suspend fun planSnapshotComparison(
  leftTimestamp: Long,
  rightTimestamp: Long,
  leftArchive: PreparedSnapshotArchive?,
  rightArchive: PreparedSnapshotArchive?,
  read: suspend (timestamp: Long, packageName: String) -> SnapshotRecord?
): SnapshotComparisonPlan? {
  if (leftTimestamp > 0 && rightTimestamp > 0) {
    if (leftTimestamp == rightTimestamp) return null
    return SnapshotComparisonPlan.TimestampRange(minOf(leftTimestamp, rightTimestamp), maxOf(leftTimestamp, rightTimestamp))
  }
  val left = leftArchive?.snapshotItem
  val right = rightArchive?.snapshotItem
  if (leftArchive != null && rightArchive != null) {
    return SnapshotComparisonPlan.ArchivePair(
      leftArchive,
      rightArchive,
      leftArchive.snapshotItem.packageName != rightArchive.snapshotItem.packageName
    )
  }
  val lists = when {
    left != null && rightTimestamp > 0 -> SnapshotComparisonLists(listOf(left), listOfNotNull(read(rightTimestamp, left.packageName)))
    right != null && leftTimestamp > 0 -> SnapshotComparisonLists(listOfNotNull(read(leftTimestamp, right.packageName)), listOf(right))
    else -> return null
  }
  return SnapshotComparisonPlan.SnapshotLists(lists)
}
