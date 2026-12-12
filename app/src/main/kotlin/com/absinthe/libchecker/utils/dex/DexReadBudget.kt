package com.absinthe.libchecker.utils.dex

import java.io.IOException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

internal const val MAX_BUFFERED_DEX_BYTES = 64L * 1024 * 1024
internal val sharedDexReadBudget = DexReadBudget(minOf(Runtime.getRuntime().maxMemory() / 8, MAX_BUFFERED_DEX_BYTES).toInt())

// Reserve the whole entry atomically. A supported DEX larger than the shared
// budget can still be read, but must run alone. Visitors borrow the DEX only.
internal class DexReadBudget(private val capacity: Int) {
  private val bytes = Semaphore(capacity, true)

  fun withEntry(size: Long, checkCancelled: () -> Unit, read: () -> Unit) {
    if (size !in 0..MAX_BUFFERED_DEX_BYTES) throw IOException("Unsupported DEX size: $size")
    val weight = size.coerceIn(1L, capacity.toLong()).toInt()
    runCatching {
      while (!bytes.tryAcquire(weight, 50, TimeUnit.MILLISECONDS)) checkCancelled()
    }.getOrElse { interrupted ->
      if (interrupted !is InterruptedException) throw interrupted
      Thread.currentThread().interrupt()
      throw CancellationException("Interrupted waiting for DEX memory", interrupted)
    }
    try {
      checkCancelled()
      read()
    } finally {
      bytes.release(weight)
    }
  }
}
