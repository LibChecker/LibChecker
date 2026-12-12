package com.absinthe.libchecker.utils

import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive

/** Bound both active work and completed results waiting for the ordered consumer. */
internal suspend fun <P, T> processInOrder(
  items: List<P>,
  limit: Int,
  prepare: suspend (Int, P) -> T,
  dispatcher: CoroutineDispatcher? = null,
  consume: suspend (T) -> Unit
) = coroutineScope {
  require(limit > 0)
  val pending = ArrayDeque<Deferred<T>>()
  val context = dispatcher ?: EmptyCoroutineContext
  for ((index, item) in items.withIndex()) {
    ensureActive()
    pending.addLast(async(context) { prepare(index, item) })
    if (pending.size == limit) consume(pending.removeFirst().await())
  }
  while (pending.isNotEmpty()) {
    ensureActive()
    consume(pending.removeFirst().await())
  }
}
