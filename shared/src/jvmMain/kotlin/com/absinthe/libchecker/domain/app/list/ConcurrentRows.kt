package com.absinthe.libchecker.domain.app.list

import java.util.concurrent.ConcurrentHashMap

actual class ConcurrentRows<V : Any> internal actual constructor() {
  private val rows = ConcurrentHashMap<String, V>()

  internal actual operator fun get(name: String): V? = rows[name]
  internal actual fun putIfAbsent(name: String, value: V): V? = rows.putIfAbsent(name, value)
  internal actual operator fun iterator(): Iterator<Map.Entry<String, V>> = rows.entries.iterator()
}
