package com.absinthe.libchecker.data.monitor

import android.os.Handler
import android.os.SystemClock
import androidx.annotation.RequiresApi
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

internal data class ProcessStart(val name: String, val userId: Int, val type: Int)

// Field 22 follows the parenthesized comm, which can itself contain spaces and ')'.
internal fun processStartTicks(stat: String): Long? = stat.substringAfterLast(") ", "").split(' ', limit = 21).getOrNull(19)?.toLongOrNull()

private fun readStartTicks(pid: Int): Long? = try {
  processStartTicks(File("/proc/$pid/stat").readText())
} catch (_: IOException) {
  null
} catch (_: SecurityException) {
  null
}

// A hosting record identifies why a process was created, not every delivery.
internal fun hostingComponent(fields: List<String>): ProcessStart? {
  val type = when (fields[4]) {
    "broadcast" -> RECEIVER
    "content provider" -> PROVIDER
    "service", "started-service", "bound-service" -> SERVICE
    else -> return null
  }
  val user = fields[0].toIntOrNull()?.takeIf { it >= 0 } ?: return null
  if (fields[5].startsWith('{') != fields[5].endsWith('}')) return null
  val name = fields[5].removeSurrounding("{", "}").substringBefore(':')
  val slash = name.indexOf('/')
  if (slash <= 0 || slash == name.lastIndex || name.lastIndexOf('/') != slash) return null
  return ProcessStart(name, user, type)
}

@RequiresApi(29)
internal class MonitorLogs(
  private val worker: Handler,
  private val maps: NativeMaps?,
  private val onNative: (NativeLoad) -> Unit,
  private val onStart: (ProcessStart) -> Unit
) {
  private var launcher = false
  private var user = 0
  private var health = NativeLogHealth(user)
  private var history: NativeLoads? = null

  @Volatile private var loads: NativeLoads? = null

  @Volatile private var reader: Process? = null
  private var retryDelay = 1000L
  private val retry = Runnable {
    synchronized(this) {
      if (loads != null && reader == null) openReader()
    }
  }
  private val trace = if (maps == null) {
    NativeTrace(worker) { uid, pid, timestamp, path ->
      loads?.resolve(uid, pid, timestamp, path)?.let(onNative)
    }
  } else {
    null
  }

  @Synchronized
  fun foreground(launcher: Boolean) {
    this.launcher = launcher
    if (loads != null && !health.supported(System.currentTimeMillis())) trace?.foreground(launcher)
  }

  @Synchronized
  fun start(user: Int) {
    if (loads != null) return
    this.user = user
    health = NativeLogHealth(user)
    retryDelay = 1000L
    trace?.foreground(launcher, 1000)
    openReader()
  }

  private fun openReader() {
    // A new cutoff per attempt prevents replaying the last logcat entry on reconnect.
    val cutoff = System.currentTimeMillis() + 1
    val loads = history?.reopen(cutoff) ?: NativeLoads(cutoff, maps?.let { it::started }, user, ::readStartTicks)
    history = loads
    this.loads = loads
    val process = try {
      ProcessBuilder(
        "/system/bin/logcat", "-b", "events", "-b", "main", "-T", "1",
        "-v", "epoch,uid", "-s", "am_proc_start:I", "nativeloader:D"
      ).start()
    } catch (_: IOException) {
      scheduleRetry()
      return
    }
    reader = process
    thread(name = "MonitorLogs", isDaemon = true) {
      val began = SystemClock.elapsedRealtime()
      try {
        process.inputStream.bufferedReader().useLines { lines ->
          for (line in lines) {
            if (reader !== process) break
            if ("am_proc_start:" in line) {
              loads.recordStart(line)?.let(onStart)
            } else {
              loads.parse(line)?.let {
                if (trace != null) {
                  synchronized(this) {
                    if (reader !== process) return@thread
                    if (health.record(it, System.currentTimeMillis())) trace.stop()
                  }
                }
                maps?.loaded(it)
                onNative(it)
              }
            }
          }
        }
      } catch (_: IOException) {
        // Closing logcat interrupts its pipe.
      } finally {
        synchronized(this) {
          if (reader === process) {
            reader = null
            process.destroyForcibly()
            if (SystemClock.elapsedRealtime() - began >= 30000) retryDelay = 1000L
            scheduleRetry()
          }
        }
      }
    }
  }

  private fun scheduleRetry() {
    if (retryDelay == 1000L || health.supported(System.currentTimeMillis())) trace?.foreground(launcher)
    health = NativeLogHealth(user)
    worker.postDelayed(retry, retryDelay)
    retryDelay = minOf(retryDelay * 2, 30000L)
  }

  @Synchronized
  fun stop() {
    worker.removeCallbacks(retry)
    trace?.stop()
    loads = null
    val process = reader ?: return
    reader = null
    process.destroyForcibly()
  }
}
