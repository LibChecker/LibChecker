package com.absinthe.libchecker.data.snapshot

import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.snapshot.list.capture.SnapshotCaptureStage
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Private, single-use staging in the same delimited protobuf format as snapshot archives. */
class FileSnapshotCaptureStage(private val file: File) : SnapshotCaptureStage {
  private val codec = ProtoSnapshotArchiveCodec()
  private val output = file.outputStream().buffered()

  // Android keeps an unlinked file alive while descriptors are open. No partial
  // payload is addressable through FileProvider, and process death releases it.
  private val input = runCatching {
    val reader = file.inputStream().buffered()
    if (!file.delete()) {
      reader.close()
      throw IOException("Cannot unlink snapshot stage")
    }
    reader
  }.getOrElse { failure ->
    output.close()
    throw failure
  }
  private var count = 0

  override fun append(items: List<SnapshotItem>) {
    for (item in items) {
      codec.write(item, output)
      count++
    }
  }

  override suspend fun exportTo(destination: OutputStream) {
    output.close()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
      currentCoroutineContext().ensureActive()
      val size = input.read(buffer)
      if (size == -1) break
      destination.write(buffer, 0, size)
    }
    destination.flush()
  }

  override suspend fun publish(batchSize: Int, insert: suspend (List<SnapshotItem>) -> Unit) {
    output.close()
    input.use { reader ->
      var remaining = count
      while (remaining > 0) {
        currentCoroutineContext().ensureActive()
        val batch = List(minOf(remaining, batchSize)) {
          checkNotNull(codec.readStaged(reader)) { "Truncated snapshot stage" }
        }
        insert(batch)
        remaining -= batch.size
      }
      check(reader.read() == -1) { "Unexpected trailing snapshot rows" }
    }
  }

  override fun close() {
    try {
      output.close()
    } finally {
      input.close()
    }
  }
}
