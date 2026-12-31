package com.absinthe.libchecker.domain.app.list

/** One render generation: viewport and background readers can claim the same package. */
expect class ConcurrentRows<V : Any> internal constructor() {
  internal operator fun get(name: String): V?
  internal fun putIfAbsent(name: String, value: V): V?
  internal operator fun iterator(): Iterator<Map.Entry<String, V>>
}
