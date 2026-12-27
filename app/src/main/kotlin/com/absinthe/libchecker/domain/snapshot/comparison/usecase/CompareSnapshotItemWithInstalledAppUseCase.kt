package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotItemFactory
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber

class CompareSnapshotItemWithInstalledAppUseCase(
  private val packageManager: PackageManager,
  private val snapshotRepository: SnapshotRepository,
  private val installedAppRepository: InstalledAppRepository,
  private val snapshotItemFactory: SnapshotItemFactory,
  private val compareSnapshotItems: CompareSnapshotItemsUseCase
) {

  suspend operator fun invoke(
    timestamp: Long,
    packageName: String
  ): SnapshotDiffItem? {
    val installed = installedAppRepository.getFreshApplication(packageName)
    val tracked = if (snapshotRepository.getTrackItem(packageName) == null) emptySet() else setOf(packageName)
    return compare(timestamp, packageName, installed, tracked)
  }

  // Broadcast batches arrive after the cache is updated. Missing keys in the result
  // represent failed reads; null values are successful comparisons with no diff.
  suspend fun compareChanges(timestamp: Long, names: Set<String>): Map<String, SnapshotDiffItem?> {
    val installed = installedAppRepository.getApplicationMap()
    val tracked = trackedPackages()
    val results = mutableMapOf<String, SnapshotDiffItem?>()
    for (name in names) {
      currentCoroutineContext().ensureActive()
      runCatching {
        results[name] = compare(timestamp, name, installed[name], tracked)
      }.getOrElseRecoverable { Timber.w(it, "Unable to compare $name") }
    }
    return results
  }

  private suspend fun trackedPackages() = snapshotRepository.getTrackItems().mapTo(mutableSetOf()) { it.packageName }

  private suspend fun compare(timestamp: Long, name: String, installed: PackageInfo?, tracked: Set<String>): SnapshotDiffItem? {
    val present = installed?.let { snapshotItemFactory.create(packageManager, it) }
    return compareSnapshotItems.compareInstalled(snapshotRepository.getSnapshot(timestamp, name), present, tracked)
  }
}
