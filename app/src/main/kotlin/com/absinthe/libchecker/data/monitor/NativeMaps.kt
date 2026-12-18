package com.absinthe.libchecker.data.monitor

import android.app.ActivityManager.RunningAppProcessInfo
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.SparseIntArray
import androidx.annotation.RequiresApi
import com.absinthe.libchecker.domain.monitor.NativeProcess
import com.absinthe.libchecker.utils.apk.ZipDataOffsetReader
import java.io.File
import java.io.IOException
import java.io.InputStream
import okio.ByteString.Companion.encodeUtf8

// Only the root UserService constructs this reader. Never wait for procfs or ZIP IO on the log thread.
@RequiresApi(29)
internal class NativeMaps(
  private val processes: () -> List<RunningAppProcessInfo>,
  private val emit: (NativeLoad) -> Unit,
  private val handler: Handler = Handler(HandlerThread("NativeMaps").apply { start() }.looper)
) {
  private val owners = LinkedHashMap<Int, NativeProcess>()
  private val seen = mutableMapOf<NativeProcess, MutableSet<String>>()
  private val files = MappedLibraries()
  private val reader = MappingReader()
  private val live = SparseIntArray()

  @Volatile private var target: Pair<String, Int>? = null
  private var lastScan = 0L
  private val scan = Runnable { target?.let { read(it) } }

  fun foreground(pkg: String?, user: Int) {
    val next = pkg?.let { it to user }
    val changed = next != target
    if (changed) target = next
    handler.post {
      if (changed) {
        handler.removeCallbacks(scan)
        files.clear()
        if (next != null) schedule()
      } else if (next != null && SystemClock.elapsedRealtime() - lastScan >= 1000 && !handler.hasCallbacks(scan)) {
        handler.post(scan)
      }
    }
  }

  fun rulesChanged() {
    handler.post {
      seen.clear()
      // A catalog change invalidates even a scan completed within the throttle window.
      if (target != null && !handler.hasCallbacks(scan)) handler.post(scan)
    }
  }

  private fun schedule() {
    handler.postDelayed(scan, 300)
    handler.postDelayed(scan, 1000)
  }

  fun started(uid: Int, pid: Int, time: Long, pkg: String?) {
    handler.post {
      owners.remove(pid)?.let { seen.remove(it) }
      if (uid % 100000 !in 10000..19999) return@post
      owners[pid] = NativeProcess(uid, pid, time)
      if (owners.size > 512) owners.remove(owners.keys.first())
      if (pkg != null && target == (pkg to uid / 100000) && !handler.hasCallbacks(scan)) schedule()
    }
  }

  fun loaded(load: NativeLoad) {
    val current = target ?: return
    if (load.packageHint != current.first || load.uid / 100000 != current.second) return
    handler.post {
      if (target !== current) return@post
      val key = NativeProcess(load.uid, load.pid, load.started)
      val names = seen.getOrPut(key) { mutableSetOf() }
      if (names.size < 4096 && names.add(load.name) && !handler.hasCallbacks(scan)) {
        handler.postDelayed(scan, 300)
      }
    }
  }

  private fun read(current: Pair<String, Int>) {
    val (pkg, user) = current
    lastScan = SystemClock.elapsedRealtime()
    val running = runCatching { processes() }.getOrNull() ?: return
    if (seen.isNotEmpty()) {
      live.clear()
      for (app in running) live.put(app.pid, app.uid)
      seen.keys.removeAll { live[it.pid] != it.uid }
    }
    for (app in running) {
      if (app.uid / 100000 != user || app.uid % 100000 !in 10000..19999 || app.pkgList?.contains(pkg) != true) continue
      if (target !== current) return
      val key = owners[app.pid]?.takeIf { it.uid == app.uid } ?: NativeProcess(app.uid, app.pid, 0)
      val names = seen.getOrPut(key) { mutableSetOf() }
      try {
        File("/proc/${app.pid}/maps").inputStream().use { input ->
          reader.forEach(input) { line ->
            if (target !== current) return
            val name = files.library(line, pkg, names) ?: return@forEach
            if (target === current && names.add(name)) {
              emit(NativeLoad(key.uid, key.pid, key.started, System.currentTimeMillis(), pkg, name, "/data/app/" !in line))
            }
          }
        }
      } catch (_: IOException) {
        // The process may have exited, or SELinux may deny access even to root.
      }
    }
  }
}

// Keep a single scratch buffer per reader. Decode only executable app mappings,
// carrying partial lines across reads (procfs can return less than requested).
internal class MappingReader {
  private val scratch = ByteArray(32 * 1024)
  private val prefix = "/data/".encodeUtf8()

  inline fun forEach(input: InputStream, consume: (String) -> Unit) {
    var bytes = scratch
    var tail = 0
    while (true) {
      if (tail == bytes.size) bytes = bytes.copyOf(bytes.size * 2)
      val count = input.read(bytes, tail, bytes.size - tail)
      val end = if (count < 0) tail else tail + count
      var start = 0
      while (start < end) {
        var stop = start
        while (stop < end && bytes[stop] != '\n'.code.toByte()) stop++
        if (stop == end && count >= 0) break
        var space = start
        while (space < stop && bytes[space] != ' '.code.toByte()) space++
        if (space + 3 < stop && bytes[space + 3] == 'x'.code.toByte()) {
          var path = space + 4
          while (path < stop && bytes[path] != '/'.code.toByte()) path++
          if (path + prefix.size < stop && prefix.rangeEquals(0, bytes, path, prefix.size)) {
            consume(String(bytes, start, stop - start))
          }
        }
        start = stop + 1
      }
      if (count < 0) return
      tail = end - start
      if (tail > 0 && start > 0) bytes.copyInto(bytes, 0, start, end)
    }
  }
}

internal class MappedLibraries(private val index: (File) -> Map<LongRange, String> = ZipDataOffsetReader::storedLibraries) {
  private val archives = mutableMapOf<String, Map<LongRange, String>>()

  fun clear() = archives.clear()

  fun library(line: String, pkg: String, seen: Set<String> = emptySet()): String? {
    val permissions = line.indexOf(' ') + 1
    if (permissions == 0 || line.getOrNull(permissions + 2) != 'x') return null
    val start = line.indexOf('/')
    if (start <= permissions + 5) return null
    val name = if (line.endsWith(".so")) line.substringAfterLast('/') else null
    if (name != null && name in seen) return null
    val path = line.substring(start)
    val installed = NativeLoads.appPath.find(path)
    if ((installed ?: NativeLoads.privatePath.find(path))?.groupValues?.get(1) != pkg) return null
    if (installed == null || !path.endsWith(".apk")) {
      return name?.takeIf { NativeLoads.library.matches(it) }
    }
    val end = line.indexOf(' ', permissions + 5)
    if (end !in (permissions + 6)..start) return null
    val offset = line.substring(permissions + 5, end).toLongOrNull(16) ?: return null
    return archives.getOrPut(path) { runCatching { index(File(path)) }.getOrDefault(emptyMap()) }
      .entries.firstOrNull { offset in it.key }?.value?.takeIf { NativeLoads.library.matches(it) }
  }
}
