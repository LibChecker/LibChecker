package com.absinthe.libchecker.domain.app.list

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

actual class ConcurrentRows<V : Any> internal actual constructor() {
  private val lock = SynchronizedObject()
  private val rows = mutableMapOf<String, V>()

  internal actual operator fun get(name: String): V? = synchronized(lock) { rows[name] }

  internal actual fun putIfAbsent(name: String, value: V): V? = synchronized(lock) {
    val existing = rows[name]
    if (existing == null) rows[name] = value
    existing
  }

  // Iteration outlives the lock. Never expose the live map to another reader.
  internal actual operator fun iterator(): Iterator<Map.Entry<String, V>> = synchronized(lock) {
    rows.toMap().entries.iterator()
  }
}
