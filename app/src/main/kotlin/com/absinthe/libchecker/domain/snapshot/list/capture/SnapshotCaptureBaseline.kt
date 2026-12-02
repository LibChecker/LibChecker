package com.absinthe.libchecker.domain.snapshot.list.capture

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

/** Only rows from the last completed capture on this installation are eligible for incremental capture. */
class SnapshotCaptureBaseline(private val file: File) {
  private val mutex = Mutex()

  suspend fun <T> capture(timestamp: Long, block: suspend (previous: Long?) -> T): T = mutex.withLock {
    val previous = try {
      DataInputStream(file.inputStream()).use { it.readLong() }
    } catch (_: IOException) {
      null
    }
    // Invalidate before writing rows, including when retrying the same timestamp.
    invalidate()
    val result = block(previous)
    try {
      DataOutputStream(file.outputStream()).use { it.writeLong(timestamp) }
    } catch (e: IOException) {
      Timber.w(e, "Could not cache the local snapshot timestamp")
    }
    result
  }

  suspend fun <T> restore(block: suspend () -> T): T = mutex.withLock {
    invalidate()
    block()
  }

  private fun invalidate() {
    if (!file.delete() && file.exists()) throw IOException("Could not invalidate the local snapshot timestamp")
  }
}
