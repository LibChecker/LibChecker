package com.absinthe.libchecker.data.monitor

internal data class RunningService<T>(val name: T, val uid: Int, val since: Long, val foreground: Boolean)

internal class ServiceChanges<T> {
  private var previous = ArrayList<RunningService<T>>()
  private var current = ArrayList<RunningService<T>>()
  private var initialized = false

  fun clear() {
    previous.clear()
    current.clear()
    initialized = false
  }

  // Reuse the snapshot and its records on the normal, unchanged polling path.
  fun add(name: T, uid: Int, since: Long, foreground: Boolean) {
    val old = previous.getOrNull(current.size)
    current += if (old != null && old.name == name && old.uid == uid && old.since == since && old.foreground == foreground) {
      old
    } else {
      RunningService(name, uid, since, foreground)
    }
  }

  fun finish(): List<RunningService<T>> {
    val changes = if (initialized && previous != current) {
      val old = previous.toHashSet()
      current.filter { it !in old && (it.foreground || it.copy(foreground = true) !in old) }
    } else {
      emptyList()
    }
    initialized = true
    previous.clear()
    val empty = previous
    previous = current
    current = empty
    return changes
  }
}

internal const val SERVICE_SAMPLE_MS = 500L

// Binder can deliver a burst of callbacks for one transition. Keep one immediate
// request, including when it arrives during a sample. Start/stop run on the worker.
internal class ServiceSamples(
  private val post: (Runnable, Long) -> Unit,
  private val remove: (Runnable) -> Unit,
  private val sample: () -> Boolean
) : Runnable {
  private var enabled = false
  private var immediate = false

  @Synchronized
  fun start() {
    enabled = true
    request()
  }

  @Synchronized
  fun stop() {
    enabled = false
    immediate = false
    remove(this)
  }

  @Synchronized
  fun request() {
    if (!enabled || immediate) return
    // Leave the timer in place until the first runnable starts. The worker
    // cancels its sibling once, outside the Binder callback.
    immediate = true
    post(this, 0)
  }

  override fun run() {
    synchronized(this) {
      if (!enabled) return
      // A timer may already have been dequeued when a callback arrived.
      if (immediate) remove(this)
      immediate = false
    }
    val success = sample()
    synchronized(this) {
      if (!success) {
        stop()
      } else if (enabled && !immediate) {
        post(this, SERVICE_SAMPLE_MS)
      }
    }
  }
}
