package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import com.absinthe.libchecker.domain.snapshot.timenode.model.SnapshotUpdatedAppItem

internal class CompareSnapshotContributionUseCase(
  private val repository: SnapshotRepository,
  private val compareInstalled: CompareSnapshotItemWithInstalledAppUseCase,
  private val compareItems: CompareSnapshotItemsUseCase
) {
  suspend operator fun invoke(app: SnapshotUpdatedAppItem, history: String?): SnapshotDiffItem? {
    val previous = app.previousSnapshotTimestamp
    val current = app.currentSnapshotTimestamp
    val (revision, rows, tracked) = SnapshotDiffCache.exclusive {
      val pair = current?.let { repository.getSnapshotPair(previous, it, app.packageName) }
      val names = if (pair == null) emptySet() else repository.getTrackItems().mapTo(mutableSetOf()) { it.packageName }
      Triple(SnapshotDiffCache.inputRevisions.value, pair, names)
    }
    // PackageManager queries and JSON decoding must not hold the lock.
    val diff = if (rows == null || (rows.first == null && rows.second == null)) {
      previous?.let { compareInstalled(it, app.packageName) }
    } else {
      compareItems(rows.first, rows.second, tracked)
    }
    return SnapshotDiffCache.exclusive {
      diff.takeIf { revision == SnapshotDiffCache.inputRevisions.value && (history == null || history == SnapshotWrites.revisions.value) }
    }
  }
}
