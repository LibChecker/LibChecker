package com.absinthe.libchecker.domain.snapshot.list.usecase

import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDropTarget
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotPruneResult
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites

class DeleteSnapshotTimeStampUseCase(
  private val snapshotRepository: SnapshotRepository,
  private val snapshotSelection: SnapshotSelection
) {

  suspend operator fun invoke(target: SnapshotDropTarget): SnapshotPruneResult = SnapshotWrites.prune(snapshotRepository, snapshotSelection, target) {
    snapshotRepository.deleteSnapshotsAndTimeStamp(target.timestamp)
  }
}
