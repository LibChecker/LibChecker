package com.absinthe.libchecker.data.monitor

import android.os.Handler
import android.os.SystemClock
import android.os.SystemProperties
import androidx.annotation.RequiresApi
import com.google.protobuf.CodedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.concurrent.thread

// Shell fallback only. A short lease bounds tracing even if the UserService is killed.
@RequiresApi(29)
internal class NativeTrace(private val worker: Handler, private val emit: (Int, Int, Long, String) -> Unit) {
  private var process: Process? = null
  private var retiring: Process? = null
  private var disabled = false
  private var watching = false
  private var standby = false
  private var launcher = false
  private val idle = Runnable { if (launcher) start(slow = true) else stop() }
  private val launch = Runnable { start(slow = false) }
  private val renewTask = Runnable { start(standby, renew = true) }
  private val retire = Runnable { synchronized(this) { finishHandoff() } }
  private val recent = TraceEvents()

  @Synchronized
  fun foreground(launcher: Boolean, delay: Long = 0) {
    if (disabled) return
    watching = true
    this.launcher = launcher
    worker.removeCallbacks(idle)
    worker.postDelayed(idle, if (launcher) 10000 else 30000)
    if ((process == null || (standby && !launcher)) && !worker.hasCallbacks(launch)) {
      worker.postDelayed(launch, delay)
    }
  }

  private fun finishHandoff() {
    worker.removeCallbacks(retire)
    retiring?.destroyForcibly()
    retiring = null
  }

  @Synchronized
  fun stop() {
    watching = false
    worker.removeCallbacks(launch)
    worker.removeCallbacks(idle)
    worker.removeCallbacks(renewTask)
    finishHandoff()
    process?.destroyForcibly()
    process = null
    recent.clear()
  }

  @Synchronized
  private fun start(slow: Boolean, renew: Boolean = false) {
    if (!watching || disabled || (process != null && !renew && standby == slow)) return
    if (process == null) {
      val flags = runCatching { SystemProperties.get("debug.atrace.tags.enableflags") }.getOrNull() ?: return
      if (flags.isNotEmpty() && flags != "0" && flags != "0x0") return
    }
    val child = runCatching {
      ProcessBuilder("/system/bin/perfetto", "--txt", "-c", "-", "-o", "-").start()
    }.getOrElse {
      disabled = process == null
      return
    }
    // Perfetto cannot retune an active pipe. Drain its last packets during the handoff.
    finishHandoff()
    retiring = process
    if (retiring != null) worker.postDelayed(retire, 700)
    val previousMode = standby
    process = child
    standby = slow
    worker.removeCallbacks(renewTask)
    worker.postDelayed(renewTask, 58000)
    thread(name = "NativeTrace", isDaemon = true) {
      val began = SystemClock.elapsedRealtime()
      try {
        child.outputStream.use { it.write(config(slow).toByteArray()) }
        child.inputStream.use { stream ->
          var lastPid = 0
          var uid = -1
          var checked = 0L
          readBionicTrace(stream) { pid, time, path ->
            val now = SystemClock.elapsedRealtime()
            val age = now - time
            if (age !in 0..1500 || !accept(child, pid, time, path)) return@readBionicTrace
            if (pid != lastPid || now - checked >= 20) {
              uid = processUid(pid) ?: return@readBionicTrace
              lastPid = pid
              checked = now
            }
            emit(uid, pid, System.currentTimeMillis() - age, path)
          }
        }
      } catch (_: IOException) {
        // Closing the session interrupts either pipe.
      } finally {
        child.destroyForcibly()
        synchronized(this) {
          if (process === child) {
            // A ROM can reject concurrent sessions. Keep the original reader if possible.
            process = retiring?.takeIf { it.isAlive }
            retiring = null
            worker.removeCallbacks(retire)
            worker.removeCallbacks(renewTask)
            if (process != null) {
              standby = previousMode
            } else if (SystemClock.elapsedRealtime() - began >= 59000) {
              worker.postDelayed(renewTask, 250)
            } else {
              disabled = true
            }
          }
        }
      }
    }
  }

  @Synchronized
  private fun accept(child: Process, pid: Int, time: Long, path: String): Boolean {
    if (child !== process && child !== retiring) return false
    return recent.add(pid, time, path)
  }

  // The trace marker contains a PID, not a UID. Never guess ownership from the top task.
  private fun processUid(pid: Int): Int? = try {
    File("/proc/$pid/status").useLines { lines ->
      lines.firstOrNull { it.startsWith("Uid:") }?.substringAfter(':')?.trimStart()?.substringBefore('\t')?.toIntOrNull()
    }
  } catch (_: IOException) {
    null
  }

  private companion object {
    fun config(slow: Boolean) = """
      buffers { size_kb: 4096 fill_policy: RING_BUFFER }
      data_sources { config { name: "linux.ftrace" ftrace_config { atrace_categories: "bionic" drain_period_ms: ${if (slow) 100 else 20} } } }
      duration_ms: 60000
      write_into_file: true
      file_write_period_ms: 100
      flush_period_ms: ${if (slow) 250 else 100}
    """
  }
}

// Concurrent readers can deliver the same constructor out of order. Keep only
// bounded identities, without retaining private paths or suppressing a reload.
internal class TraceEvents {
  private val seen = LinkedHashSet<Triple<Int, Long, String>>()

  fun add(pid: Int, time: Long, path: String): Boolean {
    if (!seen.add(Triple(pid, time, path.substringAfterLast('/')))) return false
    if (seen.size > 256) seen.remove(seen.first())
    return true
  }

  fun clear() = seen.clear()
}

// Trace.packet -> TracePacket.ftrace_events -> FtraceEventBundle.event -> FtraceEvent.print.buf.
// Stream bounded submessages rather than retaining full packets or a trace file.
internal fun readBionicTrace(input: InputStream, emit: (Int, Long, String) -> Unit) {
  val wire = CodedInputStream.newInstance(input)
  wire.messages(1) {
    wire.messages(1) {
      wire.messages(2) {
        var marker: String? = null
        val timestamp = wire.messages(3) {
          wire.messages(2) {
            val size = wire.bytesUntilLimit
            if (size in 30..4096) marker = String(wire.readRawBytes(size)) else wire.skipRawBytes(size)
          }
        }
        if (timestamp > 0) marker?.let { readConstructor(it, timestamp / 1000000, emit) }
      }
    }
  }
}

private fun readConstructor(line: String, time: Long, emit: (Int, Long, String) -> Unit) {
  if (!line.startsWith("B|")) return
  val split = line.indexOf('|', 2)
  val prefix = "|calling constructors: "
  if (split !in 3..12 || !line.startsWith(prefix, split)) return
  val pid = line.substring(2, split).toIntOrNull() ?: return
  val path = line.substring(split + prefix.length).trimEnd()
  if (pid > 0 && path.endsWith(".so") && (path.startsWith("/data/") || path.startsWith("/mnt/expand/"))) {
    emit(pid, time, path)
  }
}

// FtraceEvent.timestamp is field 1 (varint) and may follow the print message.
private inline fun CodedInputStream.messages(field: Int, body: () -> Unit): Long {
  var timestamp = 0L
  val messageTag = (field shl 3) or 2
  while (true) {
    when (val tag = readTag()) {
      0 -> return timestamp

      8 -> timestamp = readUInt64()

      messageTag -> {
        val old = pushLimit(readRawVarint32())
        body()
        if (bytesUntilLimit != 0) throw IOException("Incomplete trace message")
        popLimit(old)
      }

      else -> if (!skipField(tag)) throw IOException("Invalid trace field")
    }
  }
}
