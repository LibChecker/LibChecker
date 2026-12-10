package com.absinthe.libchecker.domain.snapshot.list.capture

import com.absinthe.libchecker.domain.snapshot.sync.SnapshotDiffCache
import com.absinthe.libchecker.domain.snapshot.sync.SnapshotWrites
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import timber.log.Timber

/** Only rows from the last completed capture on this installation are eligible for incremental capture. */
class SnapshotCaptureBaseline(private val file: File) {
  suspend fun <T> capture(timestamp: Long, block: suspend (previous: Long?) -> T): T = SnapshotWrites.mutate {
    val previous = runCatching {
      DataInputStream(file.inputStream()).use { it.readLong() }
    }.getOrElse { failure ->
      if (failure !is IOException) throw failure
      null
    }
    // A failed staged scan leaves the previous node intact. A retry of the same
    // timestamp cannot prove that its existing rows belong to this installation.
    if (previous == timestamp) invalidate()
    val result = block(previous)
    runCatching {
      DataOutputStream(file.outputStream()).use { it.writeLong(timestamp) }
    }.getOrElse { e ->
      if (e !is IOException) throw e
      Timber.w(e, "Could not cache the local snapshot timestamp")
    }
    result
  }

  suspend fun <T> restore(block: suspend () -> T): T = SnapshotWrites.mutate {
    invalidate()
    SnapshotDiffCache.mutateInputs(block)
  }

  private fun invalidate() {
    if (!file.delete() && file.exists()) throw IOException("Could not invalidate the local snapshot timestamp")
  }
}
