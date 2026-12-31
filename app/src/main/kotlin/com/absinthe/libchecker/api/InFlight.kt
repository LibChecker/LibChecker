package com.absinthe.libchecker.api

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Share only concurrent reads. If the owner leaves, a remaining caller can take over. */
internal class InFlight<K : Any, T> {
  private val active = ConcurrentHashMap<K, CompletableDeferred<T>>()

  suspend fun get(key: K, load: suspend () -> T): T {
    val mine = CompletableDeferred<T>()
    while (true) {
      currentCoroutineContext().ensureActive()
      val other = active.putIfAbsent(key, mine) ?: break
      try {
        return other.await()
      } catch (_: CancellationException) {
        currentCoroutineContext().ensureActive()
        active.remove(key, other)
      }
    }
    try {
      return load().also { mine.complete(it) }
    } catch (failure: Throwable) {
      mine.completeExceptionally(failure)
      throw failure
    } finally {
      active.remove(key, mine)
    }
  }
}
