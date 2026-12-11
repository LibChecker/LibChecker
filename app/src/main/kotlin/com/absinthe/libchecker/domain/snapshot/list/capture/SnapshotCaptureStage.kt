package com.absinthe.libchecker.domain.snapshot.list.capture

import com.absinthe.libchecker.database.entity.SnapshotItem
import java.io.Closeable
import java.io.OutputStream

interface SnapshotCaptureStage : Closeable {
  fun append(items: List<SnapshotItem>)
  suspend fun exportTo(openDestination: () -> OutputStream?): Boolean
  suspend fun publish(batchSize: Int, insert: suspend (List<SnapshotItem>) -> Unit)
}
