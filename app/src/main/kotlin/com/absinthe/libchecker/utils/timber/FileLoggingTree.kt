package com.absinthe.libchecker.utils.timber

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

class FileLoggingTree(
  scope: CoroutineScope,
  private val directory: () -> File
) : Timber.DebugTree() {

  private class Entry(val time: Long, val priority: Int, val tag: String?, val message: String)

  private class Batch {
    val entries = mutableListOf<Entry>()
    var dropped = 0L
    var share: CompletableDeferred<File?>? = null
  }

  private val lock = Any()
  private var pending = Batch()
  private val wake = Channel<Unit>(Channel.CONFLATED)

  init {
    scope.launch(Dispatchers.IO) { drain() }
  }

  override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
    // Reserve space for warnings and errors rather than evicting already accepted entries.
    val limit = when {
      priority >= Log.ERROR -> CAPACITY
      priority >= Log.WARN -> CAPACITY - 16
      else -> CAPACITY - 32
    }
    synchronized(lock) {
      if (pending.entries.size >= limit) {
        pending.dropped++
        return
      }
      // Timber includes the stack trace in message. Do not retain a Throwable or its owners.
      pending.entries.add(Entry(System.currentTimeMillis(), priority, tag, message))
    }
    wake.trySend(Unit)
  }

  // Concurrent requests can share a barrier only until the writer takes this batch.
  internal suspend fun fileForSharing(timeoutMillis: Long = 5_000): File? {
    val ready = synchronized(lock) {
      pending.share ?: CompletableDeferred<File?>().also { pending.share = it }
    }
    wake.trySend(Unit)
    // A completed barrier with no available file is distinct from a timeout.
    withTimeoutOrNull(timeoutMillis) { ready.join() } ?: throw IOException("Timed out waiting for log file")
    return ready.await()
  }

  private suspend fun drain() {
    val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())
    val name = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.getDefault()).format(Date()) + ".log"
    var file: File? = null
    var failure: Exception? = null
    for (signal in wake) {
      val batch = synchronized(lock) { pending.also { pending = Batch() } }
      try {
        if (batch.entries.isNotEmpty()) {
          val target = file?.takeIf { it.isFile } ?: openFile(name).also { file = it }
          FileOutputStream(target, true).bufferedWriter().use { output ->
            for (entry in batch.entries) {
              val level = "VDIWEA".getOrNull(entry.priority - Log.VERBOSE) ?: '?'
              output.append(formatter.format(Date(entry.time))).append(' ').append(level)
                .append('/').append(entry.tag).append(": ").appendLine(entry.message)
            }
            if (batch.dropped > 0) output.appendLine("W/FileLoggingTree: dropped ${batch.dropped} log entries")
          }
        }
        // Never report a failed earlier batch as a successful flush of the current log.
        batch.share?.let { ready ->
          val previous = failure
          if (previous == null) {
            ready.complete(file?.takeIf { it.isFile && it.length() > 0L })
          } else {
            ready.completeExceptionally(previous)
          }
          failure = null
        }
      } catch (e: Exception) {
        if (e is CancellationException) throw e
        Log.e("FileLoggingTree", "Failed to write log file", e)
        failure = if (batch.share == null) e else null
        batch.share?.completeExceptionally(e)
      }
    }
  }

  private fun openFile(name: String): File {
    val dir = directory()
    dir.mkdirs()
    val file = File(dir, name)
    file.createNewFile()
    dir.listFiles { other -> other != file && other.isFile && other.name.endsWith(".log") }
      ?.sortedByDescending { it.lastModified() }
      ?.drop(2)
      ?.forEach { it.delete() }
    return file
  }

  private companion object {
    const val CAPACITY = 256
  }
}
