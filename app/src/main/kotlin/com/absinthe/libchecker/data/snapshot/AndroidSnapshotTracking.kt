package com.absinthe.libchecker.data.snapshot

import android.content.pm.PackageManager
import com.absinthe.libchecker.database.entity.TrackItem
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.domain.snapshot.AndroidSnapshotIcon
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.track.model.TrackedAppListItem
import com.absinthe.libchecker.domain.snapshot.track.model.buildTrackedAppListItemDescription
import com.absinthe.libchecker.domain.snapshot.track.repository.SnapshotTrackChangeRepository
import com.absinthe.libchecker.domain.snapshot.track.repository.SnapshotTracking
import com.absinthe.libchecker.utils.extensions.getAppName

class AndroidSnapshotTracking(
  private val packageManager: PackageManager,
  private val installedAppRepository: InstalledAppRepository,
  private val snapshotRepository: SnapshotRepository,
  private val snapshotTrackChangeRepository: SnapshotTrackChangeRepository
) : SnapshotTracking {
  override val revisions = snapshotTrackChangeRepository.revisions

  override suspend fun trackedPackages(): Set<String> = snapshotRepository.getTrackItems().mapTo(HashSet()) { it.packageName }

  override fun getItems(): List<TrackedAppListItem> {
    return installedAppRepository.getApplicationList()
      .asSequence()
      .map {
        val label = it.getAppName(packageManager).toString()
        TrackedAppListItem(
          icon = AndroidSnapshotIcon(it),
          label = label,
          description = buildTrackedAppListItemDescription(label, it.packageName)
        )
      }
      .toList()
  }

  override suspend fun setPackageTracked(packageName: String, tracked: Boolean) {
    SnapshotDiffCache.mutateInputs {
      val item = TrackItem(packageName)
      if (tracked) {
        snapshotRepository.insertTrackItem(item)
      } else {
        snapshotRepository.deleteTrackItem(item)
      }
      snapshotRepository.deleteSnapshotDiff(packageName)
      snapshotTrackChangeRepository.markChanged()
    }
  }
}
