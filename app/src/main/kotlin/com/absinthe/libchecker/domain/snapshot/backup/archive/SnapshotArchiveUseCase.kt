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
  private val baseline: SnapshotCaptureBaseline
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

  suspend fun restore(inputStream: InputStream): RestoreResult = baseline.restore {
    val timeStampMap = mutableMapOf<Long, Int>()

    inputStream.use { stream ->
      val list = mutableListOf<SnapshotItem>()

      while (true) {
        val snapshot = codec.read(stream) ?: break
        list.add(snapshot)
        timeStampMap[snapshot.timeStamp] = timeStampMap.getOrDefault(snapshot.timeStamp, 0) + 1
        if (list.size == RESTORE_BATCH_SIZE) {
          restoreBatch(list)
          list.clear()
        }
      }

      restoreBatch(list)
      list.clear()
    }

    repository.deleteDuplicateSnapshotItems()
    timeStampMap.keys.forEach {
      repository.insertTimeStamp(TimeStampItem(it, null, null))
    }
    refreshSnapshotRepresentativeApps(repository.getTimeStamps())

    RestoreResult(timeStampMap)
  }

  private suspend fun restoreBatch(list: List<SnapshotItem>) {
    if (list.isEmpty()) {
      return
    }
    repository.insertSnapshots(list)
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
