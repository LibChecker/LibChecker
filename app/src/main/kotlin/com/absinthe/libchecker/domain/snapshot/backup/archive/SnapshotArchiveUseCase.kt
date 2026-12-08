package com.absinthe.libchecker.domain.snapshot.backup.archive

import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.database.entity.TimeStampItem
import com.absinthe.libchecker.domain.snapshot.SnapshotRepository
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureBaseline
import com.absinthe.libchecker.domain.snapshot.timenode.usecase.RefreshSnapshotRepresentativeAppsUseCase
import java.io.InputStream
import java.io.OutputStream

class SnapshotArchiveUseCase(
  private val repository: SnapshotRepository,
  private val codec: SnapshotArchiveCodec,
  private val refreshSnapshotRepresentativeApps: RefreshSnapshotRepresentativeAppsUseCase,
  private val baseline: SnapshotCaptureBaseline,
  private val restoreTransaction: suspend (suspend () -> Unit) -> Unit
) {

  suspend fun backup(outputStream: OutputStream): Int {
    var itemCount = 0
    outputStream.use { os ->
      repository.getTimeStamps().forEach { (timestamp, _, _) ->
        val backupList = repository.getSnapshots(timestamp)
        backupList.forEach {
          codec.write(it, os)
          itemCount++
        }
      }
      os.flush()
    }
    return itemCount
  }

  suspend fun restore(inputStream: InputStream): RestoreResult = inputStream.buffered().use { stream ->
    val counts = mutableMapOf<Long, Int>()
    baseline.restore {
      restoreTransaction {
        val batch = mutableListOf<SnapshotItem>()
        while (true) {
          val snapshot = codec.read(stream) ?: break
          batch.add(snapshot)
          counts[snapshot.timeStamp] = counts.getOrDefault(snapshot.timeStamp, 0) + 1
          if (batch.size == RESTORE_BATCH_SIZE) {
            repository.insertSnapshots(batch)
            batch.clear()
          }
        }
        // Surface provider close errors before committing. The outer use also covers setup failures.
        stream.close()
        if (batch.isNotEmpty()) repository.insertSnapshots(batch)

        repository.deleteDuplicateSnapshotItems()
        for (timestamp in counts.keys) {
          val existing = repository.getTimeStamp(timestamp)
          repository.insertTimeStamp(TimeStampItem(timestamp, null, existing?.systemProps))
        }
        refreshSnapshotRepresentativeApps(repository.getTimeStamps())
      }
    }
    RestoreResult(counts)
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
