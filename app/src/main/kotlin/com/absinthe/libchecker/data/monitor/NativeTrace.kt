package com.absinthe.libchecker.data.monitor

import android.os.Handler
import android.os.SystemClock
import android.os.SystemProperties
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.concurrent.thread
import okio.BufferedSource
import okio.buffer
import okio.source

// Linker trace. A short lease bounds tracing even if the UserService is killed.
@RequiresApi(29)
internal class NativeTrace(
  private val worker: Handler,
  private val onTiming: (Int, Long, Long) -> Unit,
  private val emit: (Int, Int, Long, String, Long, Int) -> Unit
) {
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
  fun foreground(launcher: Boolean, delay: Long = 0, timingOnly: Boolean = false) {
    if (disabled) return
    watching = true
    this.launcher = launcher && !timingOnly
    worker.removeCallbacks(idle)
    val timeout = when {
      timingOnly -> 5000L
      launcher -> 10000L
      else -> 30000L
    }
    worker.postDelayed(idle, timeout)
    if ((process == null || (standby && !this.launcher)) && !worker.hasCallbacks(launch)) {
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
          readBionicTrace(stream, worker, { pid, constructor, duration ->
            if (accept(child, pid, constructor, "")) onTiming(pid, constructor, duration)
          }) { pid, time, path, tid ->
            val now = SystemClock.elapsedRealtime()
            val age = now - time / 1000000
            if (age !in 0..1500 || !accept(child, pid, time, path)) return@readBionicTrace
            if (pid != lastPid || now - checked >= 20) {
              uid = processUid(pid) ?: return@readBionicTrace
              lastPid = pid
              checked = now
            }
            emit(uid, pid, System.currentTimeMillis() - age, path, time, tid)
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
@JvmOverloads
internal fun readBionicTrace(
  input: InputStream,
  worker: Handler? = null,
  onTiming: (Int, Long, Long) -> Unit,
  emit: (Int, Long, String, Int) -> Unit
) {
  val timeline = LinkerTimeline(worker, onTiming)
  val wire = TraceReader(input.source().buffer())
  try {
    wire.messages(1) {
      wire.messages(1, onValue = { tag, value ->
        if (tag == 336 && value != 0L) timeline.reset() // TracePacket.previous_packet_dropped
      }) {
        wire.messages(2, onValue = { tag, value ->
          if (tag == 24 && value != 0L) timeline.reset() // FtraceEventBundle.lost_events
        }) event@{
          var marker: String? = null
          var tid = 0
          var timestamp = 0L
          wire.messages(3, onValue = { tag, value ->
            if (tag == 8) timestamp = value
            if (tag == 16) tid = value.toInt()
          }) {
            wire.messages(2) { marker = wire.readMarker() }
          }
          // Trace fields can follow the marker. Never publish before the event is complete.
          val line = marker ?: return@event
          if (timestamp <= 0 || line.isEmpty()) {
            timeline.reset()
          } else if (line.startsWith("B|")) {
            val split = line.indexOf('|', 2)
            val pid = if (split in 3..12) line.substring(2, split).toIntOrNull() else null
            if (pid == null || pid <= 0) {
              timeline.reset()
              return@event
            }
            val name = line.substring(split + 1)
            val path = if (name.startsWith(CONSTRUCTORS) && name.endsWith(".so")) {
              name.substring(CONSTRUCTORS.length).takeIf { it.startsWith("/data/") || it.startsWith("/mnt/expand/") }
            } else {
              null
            }
            if (path != null) emit(pid, timestamp, path, tid)
            if (tid <= 0) return@event
            val target = if (name.startsWith("dlopen: ") && name.endsWith(".so")) name.substring(8) else null
            timeline.add(LinkerMarker(timestamp, tid, pid, false, target, path))
          } else if (line == "E" || line.startsWith("E|")) {
            val pid = if (line.length > 2) line.substring(2).toIntOrNull() ?: -1 else 0
            timeline.add(LinkerMarker(timestamp, tid, pid, true))
          }
        }
      }
    }
    timeline.finish()
  } finally {
    timeline.reset()
  }
}

// A pipe read can split one Perfetto flush between CPU bundles. Hold a timestamp
// watermark for a full slow flush period, including while the reader is blocked.
// Only timing is delayed. Constructors are delivered immediately above.
private class LinkerTimeline(
  private val worker: Handler?,
  private val onTiming: (Int, Long, Long) -> Unit
) {
  private val threads = LinkedHashMap<Int, LinkerStack>()
  private val markers = ArrayList<LinkerMarker>()
  private var watermark = 0L
  private var lastDrain = 0L
  private val drain = Runnable { finishWindow() }

  @Synchronized
  fun add(marker: LinkerMarker) {
    // A busy pipe (or offline replay) can span many flush periods without blocking.
    // Drain only the older prefix, retaining recent events from every CPU.
    if (marker.time - lastDrain >= 100_000_000L || markers.size >= 8192) {
      flush(marker.time - 250_000_000L)
      lastDrain = marker.time
    }
    if (markers.size >= 8192) reset()
    markers.add(marker)
    if (watermark == 0L) schedule(marker.time)
  }

  private fun schedule(time: Long) {
    watermark = time
    worker?.postDelayed(drain, 250L)
  }

  @Synchronized
  private fun finishWindow() {
    flush(watermark)
    watermark = 0L
    if (markers.isNotEmpty()) schedule(markers.last().time)
  }

  @Synchronized
  fun finish() = flush(Long.MAX_VALUE)

  private fun flush(through: Long) {
    markers.sortBy { it.time }
    var count = 0
    for (marker in markers) {
      if (marker.time > through) break
      count++
      val (time, tid, pid, end, target, path) = marker
      var stack = threads[tid]
      if (stack != null && (time < stack.last || (pid != 0 && stack.pid != pid) || stack.full)) {
        threads.remove(tid)
        stack = null
      }
      if (end) {
        if (stack?.end(time, onTiming) == true) threads.remove(tid)
      } else {
        if (stack == null && target != null) {
          if (threads.size >= 128) threads.remove(threads.keys.first())
          stack = LinkerStack(pid)
          threads[tid] = stack
        }
        stack?.begin(time, target, path)
      }
    }
    markers.subList(0, count).clear()
  }

  @Synchronized
  fun reset() {
    worker?.removeCallbacks(drain)
    watermark = 0L
    lastDrain = 0L
    threads.clear()
    markers.clear()
  }
}

private data class LinkerMarker(val time: Long, val tid: Int, val pid: Int, val end: Boolean, val target: String? = null, val path: String? = null)

private const val CONSTRUCTORS = "calling constructors: "

// Keep every nested B/E inside a dlopen, even unrelated short markers. Only the
// requested library's constructor is eligible, never an automatically loaded dependency.
private class LinkerStack(val pid: Int) {
  private class Frame(val target: String?, val start: Long, var constructor: Long = 0)
  private val frames = ArrayDeque<Frame>()
  val full get() = frames.size >= 64
  var last = 0L

  fun begin(time: Long, target: String?, path: String?) {
    last = time
    val parent = frames.lastOrNull()
    val requested = parent?.target
    if (requested != null && path != null) {
      val matches = requested == path || ('/' !in requested && path.substringAfterLast('/') == requested)
      if (parent.constructor != 0L) {
        parent.constructor = -1L
      } else if (matches) {
        parent.constructor = time
      }
    }
    frames.addLast(Frame(target, time))
  }

  fun end(time: Long, onTiming: (Int, Long, Long) -> Unit): Boolean {
    last = time
    val frame = frames.removeLast()
    if (frame.constructor > frame.start && time > frame.constructor) onTiming(pid, frame.constructor, time - frame.start)
    return frames.isEmpty()
  }
}

// Perfetto is an open-ended pipe. Wire's ProtoReader.skip() buffers a whole
// length-delimited field, so skip unrelated packets directly on the Okio source.
private class TraceReader(private val source: BufferedSource) {
  private var remaining = Long.MAX_VALUE

  inline fun messages(field: Int, onValue: (Int, Long) -> Unit = { _, _ -> }, body: () -> Unit) {
    val messageTag = (field shl 3) or 2
    while (remaining > 0 && !source.exhausted()) {
      when (val tag = readTag()) {
        8, 16, 24, 336 -> onValue(tag, varint())

        messageTag -> {
          val length = length()
          val after = remaining - length
          remaining = length
          body()
          if (remaining != 0L) throw IOException("Incomplete trace message")
          remaining = after
        }

        else -> skip(tag)
      }
    }
  }

  fun readMarker(): String {
    val size = remaining
    remaining = 0
    if (size in 1..4096) return source.readUtf8(size).trimEnd()
    source.skip(size)
    return ""
  }

  private fun readTag(): Int {
    val tag = varint().toInt()
    if (tag ushr 3 == 0) throw IOException("Invalid trace tag")
    return tag
  }

  private fun varint(): Long {
    var result = 0L
    for (shift in 0..63 step 7) {
      if (remaining == 0L) throw IOException("Truncated trace field")
      remaining--
      val byte = source.readByte().toInt()
      result = result or ((byte and 0x7f).toLong() shl shift)
      if (byte >= 0) return result
    }
    throw IOException("Malformed trace varint")
  }

  private fun length(): Long {
    val size = varint()
    if (size !in 0..minOf(remaining, Int.MAX_VALUE.toLong())) throw IOException("Invalid trace length")
    return size
  }

  private fun skip(tag: Int, depth: Int = 0) {
    val size = when (tag and 7) {
      0 -> {
        varint()
        return
      }

      1 -> 8L

      2 -> length()

      3 -> {
        if (depth >= 64) throw IOException("Trace groups nested too deeply")
        while (true) {
          val next = readTag()
          if (next == tag + 1) return
          skip(next, depth + 1)
        }
        return
      }

      5 -> 4L

      else -> throw IOException("Invalid trace field")
    }
    if (size > remaining) throw IOException("Truncated trace field")
    source.skip(size)
    remaining -= size
  }
}
