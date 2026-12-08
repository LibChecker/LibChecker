package com.absinthe.libchecker.domain.snapshot.list.usecase

import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDropTarget
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites

class DeleteSnapshotTimeStampUseCase(
  private val snapshotRepository: SnapshotRepository,
  private val snapshotSelection: SnapshotSelection
) {

  suspend operator fun invoke(target: SnapshotDropTarget): Result = SnapshotWrites.mutate {
    SnapshotDiffCache.exclusive {
      snapshotRepository.recoverSelection(snapshotSelection)
      check(target == SnapshotWrites.target(target.timestamp)) { "Snapshot history changed during confirmation" }
      snapshotRepository.deleteSnapshotsAndTimeStamp(target.timestamp)
      val remainingTimeStamps = snapshotRepository.getTimeStamps()
      snapshotSelection.reconcile(remainingTimeStamps)
      Result(
        remainingTimeStamps = remainingTimeStamps,
        selectedTimestamp = snapshotSelection.getCurrentTimestamp()
      )
    }
  }

  data class Result(
    val remainingTimeStamps: List<TimeStampItem>,
    val selectedTimestamp: Long
  )
}
