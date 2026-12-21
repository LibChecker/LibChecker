package com.absinthe.libchecker.data.monitor

internal data class NativeLoad(
  val uid: Int,
  val pid: Int,
  val started: Long,
  val timestamp: Long,
  val packageHint: String?,
  val name: String,
  val privateCopy: Boolean = false,
  val tid: Int = 0,
  val constructorNs: Long = 0
) {
  fun isFresh(now: Long = System.currentTimeMillis()) = now - timestamp in 0..1500
}

// A process start replaces any previous use of the PID. Trace delivery can race logcat.
internal class NativeLoads(
  private val since: Long,
  private val onProcess: ((Int, Int, Long, String?) -> Unit)? = null,
  private val user: Int? = null,
  private val startTicks: (Int) -> Long? = { null }
) {
  private data class Owner(val uid: Int, val time: Long, val pkg: String?, val ticks: Long?, val pending: Boolean = false)

  private val owners = LinkedHashMap<Int, Owner>()

  @Synchronized
  fun reopen(cutoff: Long) = NativeLoads(cutoff, onProcess, user, startTicks).also { next ->
    // A PID can be recycled while logcat is stopped. Check only PIDs that load again.
    for ((pid, owner) in owners) next.owners[pid] = owner.copy(pending = true)
  }

  // Parse am_proc_start once for both PID attribution and component delivery.
  @Synchronized
  fun recordStart(line: String): ProcessStart? {
    val marker = "am_proc_start:"
    val start = line.indexOf(marker)
    if (start < 0) return null
    val header = line.substring(0, start).trim().split(WHITESPACE)
    if (header.size != 4 && (header.size != 5 || (header[1] != "1000" && header[1] != "system"))) return null
    val time = timestamp(header[0]) ?: return null
    val record = line.substring(start + marker.length).trim()
    if (!record.startsWith('[') || !record.endsWith(']')) return null
    val fields = record.substring(1, record.lastIndex).split(',', limit = 6)
    if (fields.size != 6) return null
    // Older logcat versions omit UID. Keep component events without trusting them for attribution.
    if (header.size == 5) {
      val pid = fields[1].toIntOrNull() ?: return null
      val uid = fields[2].toIntOrNull() ?: return null
      if (user != null && uid / 100000 != user) return hostingComponent(fields)
      val pkg = fields[5].removePrefix("{").substringBefore('/', "").ifEmpty { null }
      owners.remove(pid)
      if (uid % 100000 in 10000..19999) owners[pid] = Owner(uid, time, pkg, startTicks(pid))
      onProcess?.invoke(uid, pid, time, pkg)
      if (owners.size > 512) owners.remove(owners.keys.first())
    }
    return hostingComponent(fields)
  }

  fun parse(line: String): NativeLoad? {
    val marker = "nativeloader: Load "
    if (!line.endsWith(": ok")) return null
    val markerAt = line.indexOf(marker)
    if (markerAt < 0) return null
    val start = markerAt + marker.length
    val end = line.indexOf(" using ", start)
    if (end <= start || line.startsWith("APEX ", end + 7) || line.startsWith("system ", end + 7)) return null
    val path = line.substring(start, end)
    val header = line.substring(0, markerAt).trim().split(WHITESPACE)
    if (header.size != 5) return null
    val uid = header[1].toIntOrNull() ?: return null
    val pid = header[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
    val time = timestamp(header[0]) ?: return null
    return resolve(uid, pid, time, path, header[3].toIntOrNull() ?: 0)
  }

  private fun owner(uid: Int, pid: Int): Owner? {
    val owner = owners[pid]?.takeIf { it.uid == uid } ?: return null
    if (!owner.pending) return owner
    if (owner.ticks != null && owner.ticks == startTicks(pid)) {
      return owner.copy(pending = false).also { owners[pid] = it }
    }
    owners.remove(pid)
    // Root maps must also stop using the old start time.
    onProcess?.invoke(uid, pid, 0, null)
    return null
  }

  @Synchronized
  fun resolve(uid: Int, pid: Int, time: Long, path: String, tid: Int = 0, constructorNs: Long = 0): NativeLoad? {
    if (user != null && uid / 100000 != user) return null
    if (uid % 100000 !in 10000..19999 || time < since) return null
    if ('/' in path && !path.startsWith("/data/") && !path.startsWith("/mnt/expand/")) return null
    val name = path.substringAfterLast('/')
    if (!library.matches(name)) return null
    val owner = owner(uid, pid)
    if (owner != null && owner.time > time) return null
    val installed = path.startsWith("/data/app/")
    val match = when {
      installed -> appPath.find(path)
      path.startsWith("/data/") -> privatePath.find(path)
      else -> null
    }
    val pathPackage = match?.groupValues?.get(1)
    if (pathPackage != null && owner?.pkg != null && pathPackage != owner.pkg) return null
    // Shared UIDs require an unambiguous owner. Never guess from the top activity.
    return NativeLoad(uid, pid, owner?.time ?: 0L, time, pathPackage ?: owner?.pkg, name, !installed && match != null, tid, constructorNs)
  }

  private fun timestamp(value: String) = value.toDoubleOrNull()?.let { (it * 1000).toLong() }?.takeIf { it >= since }

  companion object {
    val appPath = Regex("^/data/app/(?:~~[^/]+/)?([a-zA-Z0-9_.]+)-[^/]+/")
    val privatePath = Regex("^/data/(?:data/|user(?:_de)?/[0-9]+/)([a-zA-Z0-9_.]+)/")
    val library = Regex("[a-zA-Z0-9_.+-]{1,250}\\.so")
    private val WHITESPACE = Regex("\\s+")
  }
}

// Only fresh loads from the monitored user count. A quiet interval lets the
// next foreground change probe again on devices with partial log coverage.
internal class NativeLogHealth(private val user: Int) {
  private var last: NativeLoad? = null
  private var supportedUntil = 0L

  fun supported(now: Long) = supportedUntil - now in 1..30000

  // Return true only on the transition to sufficient log coverage.
  fun record(load: NativeLoad, now: Long): Boolean {
    if (load.uid / 100000 != user || !load.isFresh(now)) return false
    val previous = last
    last = load
    val wasSupported = supported(now)
    if (!wasSupported && (previous == null || now - previous.timestamp !in 0..30000 || previous.name == load.name)) return false
    supportedUntil = now + 30000
    return !wasSupported
  }
}

// A trace can arrive before or after logcat/maps. Never infer elapsed time from
// the gap between sources. Only use the measured interval for the same load.
internal class NativeTimings {
  private val completed = LinkedHashMap<NativeLoad, Long>()
  private val selected = LinkedHashMap<NativeLoad, Long?>()
  private var current: NativeLoad? = null

  private fun NativeLoad.matches(trace: NativeLoad, duration: Long): Boolean {
    if (uid != trace.uid || pid != trace.pid || started != trace.started || name != trace.name) return false
    if (packageHint != null && trace.packageHint != null && packageHint != trace.packageHint) return false
    if (constructorNs != 0L) return constructorNs == trace.constructorNs
    if (tid != 0 && tid != trace.tid) return false
    // A mapping may precede constructors, but cannot predate the outer dlopen.
    // Account for millisecond rounding when converting the trace clock.
    val earliest = if (tid == 0) -(duration / 1_000_000) - 2 else -2L
    return privateCopy == trace.privateCopy && timestamp - trace.timestamp in earliest..1500L
  }

  @Synchronized
  fun select(load: NativeLoad): Long? {
    current = load
    val duration = measured(load)
    selected[load] = duration
    if (selected.size > 256) selected.remove(selected.keys.first())
    return duration
  }

  @Synchronized
  fun measured(load: NativeLoad): Long? {
    // Keep the first matched duration even if the same file is loaded again.
    return selected[load] ?: completed.entries.lastOrNull { load.matches(it.key, it.value) }?.value
  }

  @Synchronized
  fun complete(trace: NativeLoad, duration: Long): NativeLoad? {
    if (duration <= 0 || trace.constructorNs <= 0) return null
    completed[trace] = duration
    if (completed.size > 256) completed.remove(completed.keys.first())
    for (entry in selected.entries) {
      if (entry.value == null && entry.key.matches(trace, duration)) entry.setValue(duration)
    }
    return current?.takeIf { it.matches(trace, duration) }
  }

  @Synchronized
  fun clear() {
    current = null
    completed.clear()
    selected.clear()
  }
}
