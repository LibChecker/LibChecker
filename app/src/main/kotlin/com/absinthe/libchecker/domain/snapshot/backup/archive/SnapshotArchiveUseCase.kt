package com.absinthe.libchecker.domain.snapshot.backup.archive

import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureBaseline
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureStage
import com.absinthe.libchecker.domain.snapshot.selection.SnapshotSelection
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.RefreshSnapshotRepresentativeAppsUseCase
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

class SnapshotArchiveUseCase(
  private val repository: SnapshotRepository,
  private val codec: SnapshotArchiveCodec,
  private val refreshSnapshotRepresentativeApps: RefreshSnapshotRepresentativeAppsUseCase,
  private val baseline: SnapshotCaptureBaseline,
  private val selection: SnapshotSelection,
  private val openStage: () -> SnapshotCaptureStage
) {

  suspend fun backup(openDestination: () -> OutputStream?): Int? = openStage().use { stage ->
    val count = SnapshotWrites.exclusive {
      var total = 0
      for (node in repository.getTimeStamps()) {
        currentCoroutineContext().ensureActive()
        repository.forEachArchivePage(node.timestamp) { rows ->
          stage.append(rows)
          total += rows.size
        }
      }
      total
    }
    currentCoroutineContext().ensureActive()
    if (count == 0) return@use 0
    if (stage.exportTo(openDestination)) count else null
  }

  suspend fun restore(inputStream: InputStream): RestoreResult = inputStream.buffered().use { stream ->
    openStage().use { stage ->
      val counts = mutableMapOf<Long, Int>()
      val batch = mutableListOf<SnapshotItem>()
      while (true) {
        currentCoroutineContext().ensureActive()
        val snapshot = codec.read(stream) ?: break
        require(snapshot.timeStamp > 0 && snapshot.packageName.isNotBlank()) { "Invalid snapshot identity" }
        batch.add(snapshot)
        counts[snapshot.timeStamp] = counts.getOrDefault(snapshot.timeStamp, 0) + 1
        if (batch.size == RESTORE_BATCH_SIZE) {
          stage.append(batch)
          batch.clear()
        }
      }
      if (batch.isNotEmpty()) stage.append(batch)
      // Surface provider close errors before invalidating the local baseline or publishing rows.
      stream.close()
      require(counts.isNotEmpty()) { "Empty snapshot archive" }
      publish(stage, counts)
      RestoreResult(counts)
    }
  }

  private suspend fun publish(stage: SnapshotCaptureStage, counts: Map<Long, Int>) {
    baseline.restore {
      repository.publish(selection) {
        stage.publish(RESTORE_BATCH_SIZE, repository::insertSnapshots)
        repository.deleteDuplicateSnapshotItems(counts.keys)
        for (timestamp in counts.keys) {
          val existing = repository.getTimeStamp(timestamp)
          repository.insertTimeStamp(TimeStampItem(timestamp, null, existing?.systemProps))
        }
        refreshSnapshotRepresentativeApps.refreshLocked()
        counts.keys.maxOrNull()
      }
    }
  }

  data class RestoreResult(
    val timeStampCounts: Map<Long, Int>
  ) {
    val latestTimeStamp: Long?
      get() = timeStampCounts.keys.maxOrNull()
  }

  private companion object {
    const val RESTORE_BATCH_SIZE = 200
  }
}
