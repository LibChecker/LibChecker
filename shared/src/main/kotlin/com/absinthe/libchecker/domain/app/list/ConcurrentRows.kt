package com.absinthe.libchecker.domain.app.list

import java.util.concurrent.ConcurrentHashMap

/** One generation. A background pass and visible rows can claim the same package concurrently. */
class ConcurrentRows<V : Any> internal constructor() {
  private val rows = ConcurrentHashMap<String, V>()

  internal operator fun get(name: String): V? = rows[name]
  internal fun putIfAbsent(name: String, value: V): V? = rows.putIfAbsent(name, value)
  internal operator fun iterator() = rows.entries.iterator()
}
