package com.absinthe.libchecker.domain.snapshot.timenode.usecase

import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.SnapshotSettingsRepository
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites

class UpdateSnapshotAutoRemoveThresholdUseCase(
  private val snapshotSettingsRepository: SnapshotSettingsRepository,
  private val snapshotRepository: SnapshotRepository,
  private val snapshotSelection: SnapshotSelection
) {

  val currentThreshold: Int
    get() = snapshotSettingsRepository.autoRemoveThreshold

  suspend fun disable() = SnapshotWrites.exclusive {
    snapshotSettingsRepository.autoRemoveThreshold = DISABLED_THRESHOLD
  }

  suspend fun enableAndRetainLatest(threshold: Int): List<TimeStampItem> = SnapshotWrites.mutate {
    SnapshotDiffCache.exclusive {
      snapshotRepository.recoverSelection(snapshotSelection)
      require(threshold > 0)
      snapshotRepository.retainLatestSnapshots(threshold)
      snapshotSettingsRepository.autoRemoveThreshold = threshold
      snapshotRepository.getTimeStamps().also(snapshotSelection::reconcile)
    }
  }

  private companion object {
    private const val DISABLED_THRESHOLD = -1
  }
}
