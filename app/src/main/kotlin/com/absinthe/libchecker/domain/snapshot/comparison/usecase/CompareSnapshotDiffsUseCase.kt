package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import com.absinthe.libchecker.database.entity.SnapshotDiffStoringItem
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonKey
import com.absinthe.libchecker.domain.snapshot.comparison.presentation.SnapshotComparisonReader
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.model.SnapshotRecord
import com.absinthe.libchecker.domain.snapshot.model.rememberDetailSource
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.track.usecase.CompareTrackedSnapshotListsUseCase
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber

class CompareSnapshotDiffsUseCase(
  private val snapshotRepository: SnapshotRepository,
  private val compareTrackedSnapshotLists: CompareTrackedSnapshotListsUseCase,
  private val compareSnapshotWithInstalledApps: CompareSnapshotWithInstalledAppsUseCase
) : SnapshotComparisonReader {
  // An older scan must not evict the cache entries of a newer reader.
  private var latestReader = 0L

  private data class Inputs(
    val revision: Long,
    val inputRevision: Long,
    val previous: Map<String, SnapshotComparisonKey>,
    val tracked: List<TrackItem>
  )

  private class Details(val previous: List<SnapshotItem>, val stored: List<SnapshotDiffStoringItem>)

  suspend operator fun invoke(
    previousTimestamp: Long,
    currentTimestamp: Long? = null,
    shouldClearDiff: Boolean = false,
    onlyPackage: String? = null,
    onProgress: (Int) -> Unit
  ): List<SnapshotDiffItem>? {
    require(!shouldClearDiff || onlyPackage == null) { "A single-package query cannot reset the shared cache" }
    if (shouldClearDiff) SnapshotDiffCache.invalidateLive { snapshotRepository.deleteAllSnapshotDiffItems() }
    if (currentTimestamp != null) {
      return compareTrackedSnapshotLists.byTimestamp(previousTimestamp, currentTimestamp, onlyPackage)
    }

    var reader: Long? = null
    while (true) {
      currentCoroutineContext().ensureActive()
      val inputs = SnapshotDiffCache.exclusive {
        if (previousTimestamp == 0L) return@exclusive null
        val previous = snapshotRepository.getComparisonKeys(previousTimestamp, onlyPackage) ?: return@exclusive null
        // Retrying a stale inventory or configuration must not overtake a newer reader.
        // Exact queries may reuse the cache, but never supersede a full reader or prune its entries.
        if (onlyPackage == null && reader == null) reader = ++latestReader
        val tracked = if (onlyPackage == null) snapshotRepository.getTrackItems() else listOfNotNull(snapshotRepository.getTrackItem(onlyPackage))
        Inputs(SnapshotDiffCache.liveRevision, SnapshotDiffCache.inputRevisions.value, previous, tracked)
      } ?: return emptyList()

      val plan = compareSnapshotWithInstalledApps.prepare(inputs.previous, inputs.tracked, onlyPackage)
      val details = SnapshotDiffCache.exclusive {
        // A restore can replace even the same timestamp and row IDs during enumeration.
        if (inputs.revision != SnapshotDiffCache.liveRevision) return@exclusive null
        // An exact selection does not tell us the total size of the baseline.
        val count = inputs.previous.size.takeIf { onlyPackage == null }
        val previous = snapshotRepository.getComparisonDetails(previousTimestamp, plan.baseline, count)
        val stored = runCatching { snapshotRepository.getSnapshotDiffs(plan.scanNames) }.getOrElseRecoverable {
          Timber.w(it, "Failed to read snapshot diff cache")
          emptyList()
        }
        Details(previous, stored)
      } ?: continue

      currentCoroutineContext().ensureActive()
      val result = compareSnapshotWithInstalledApps(previousTimestamp, plan, details.previous, details.stored, onProgress) ?: continue
      val current = SnapshotDiffCache.exclusive {
        currentCoroutineContext().ensureActive()
        if (inputs.revision != SnapshotDiffCache.liveRevision) return@exclusive false
        if (reader == latestReader) {
          runCatching { snapshotRepository.publishSnapshotDiffs(result.pending, result.installedPackages) }.getOrElseRecoverable {
            Timber.w(it, "Failed to write snapshot diff cache")
          }
        }
        currentCoroutineContext().ensureActive()
        true
      }
      if (current) {
        if (onlyPackage == null) result.rows.rememberDetailSource(previousTimestamp, null, inputs.inputRevision)
        return result.rows
      }
    }
  }

  internal suspend fun forDetail(item: SnapshotDiffItem): SnapshotDiffItem {
    val source = item.detailSource ?: return item

    // Live invalidations also cover unrelated packages. Pin history and tracking,
    // then verify the selected package itself against the exact result.
    suspend fun isCurrent() = SnapshotDiffCache.exclusive { source.revision == SnapshotDiffCache.inputRevisions.value }
    return withContext(Dispatchers.IO) {
      if (!isCurrent()) return@withContext item
      val exact = runCatching {
        invoke(source.previous, source.current, onlyPackage = item.packageName) {}?.singleOrNull()
      }.getOrElseRecoverable {
        Timber.w(it, "Failed to recover snapshot details")
        null
      }
      exact?.takeIf { it.sameComparisonTarget(item) && isCurrent() } ?: item
    }
  }

  private fun SnapshotDiffItem.sameComparisonTarget(other: SnapshotDiffItem) = packageName == other.packageName && deleted == other.deleted && newInstalled == other.newInstalled &&
    updateTime == other.updateTime && versionCodeDiff == other.versionCodeDiff &&
    archivedDiff == other.archivedDiff && packageSizeDiff == other.packageSizeDiff

  override suspend fun compareRange(previous: Long, current: Long) = invoke(previous, current, onProgress = {})

  override suspend fun compareLists(
    previousItems: List<SnapshotRecord>,
    currentItems: List<SnapshotRecord>
  ): List<SnapshotDiffItem>? {
    return compareTrackedSnapshotLists(previousItems, currentItems)
  }
}
