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
