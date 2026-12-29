package com.absinthe.libchecker.utils.dex

import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException

internal const val MAX_BUFFERED_DEX_BYTES = 64L * 1024 * 1024
internal val sharedDexReadBudget = DexReadBudget(minOf(Runtime.getRuntime().maxMemory() / 8, MAX_BUFFERED_DEX_BYTES).toInt())

// Reserve the whole entry atomically. A supported DEX larger than the shared
// budget can still be read, but must run alone. Visitors borrow the DEX only.
internal class DexReadBudget(private val capacity: Int) {
  private val bytes = Semaphore(capacity, true)

  // One reclaimable allocation for sequential scans. No parsed state or strong reference
  // survives the workspace. Every new owner overwrites the full entry before opening a view.
  private val spare = AtomicReference<WeakReference<ByteArray>?>()

  private fun acquire(size: Long, checkCancelled: () -> Unit, wait: Boolean = true): Int {
    if (size !in 0..MAX_BUFFERED_DEX_BYTES) throw IOException("Unsupported DEX size: $size")
    val weight = size.coerceIn(1L, capacity.toLong()).toInt()
    runCatching {
      while (!bytes.tryAcquire(weight, if (wait) 50 else 0, TimeUnit.MILLISECONDS)) {
        if (!wait) return 0
        checkCancelled()
      }
    }.getOrElse { interrupted ->
      if (interrupted !is InterruptedException) throw interrupted
      Thread.currentThread().interrupt()
      throw CancellationException("Interrupted waiting for DEX memory", interrupted)
    }
    try {
      checkCancelled()
      return weight
    } catch (failure: Throwable) {
      bytes.release(weight)
      throw failure
    }
  }

  fun withEntry(size: Long, checkCancelled: () -> Unit, read: () -> Unit) {
    val weight = acquire(size, checkCancelled)
    try {
      read()
    } finally {
      bytes.release(weight)
    }
  }

  // Each traversal owns one buffer. Its quota follows the allocation, including between
  // entries. Drop the entire reservation before growing to avoid two readers waiting on each other.
  inner class Workspace : AutoCloseable {
    private var buffer: ByteArray? = null
    private var reserved = 0

    fun borrow(size: Long, checkCancelled: () -> Unit): ByteArray {
      if (size !in 0..MAX_BUFFERED_DEX_BYTES) throw IOException("Unsupported DEX size: $size")
      buffer?.takeIf { it.size >= size }?.let {
        checkCancelled()
        return it
      }
      close()
      takeSpare(size, checkCancelled)?.let {
        buffer = it
        return it
      }
      reserved = acquire(size, checkCancelled)
      return ByteArray(size.toInt()).also { buffer = it }
    }

    private fun takeSpare(size: Long, checkCancelled: () -> Unit): ByteArray? {
      val cached = spare.getAndSet(null)?.get() ?: return null
      if (cached.size < size) return null
      // Charge the allocation, not the shorter entry. Never block while holding a spare.
      reserved = acquire(cached.size.toLong(), checkCancelled, wait = false)
      return cached.takeIf { reserved > 0 }
    }

    override fun close() {
      val previous = buffer
      buffer = null
      if (reserved > 0) bytes.release(reserved)
      reserved = 0
      if (previous != null && previous.size in 1..capacity / 2) spare.set(WeakReference(previous))
    }
  }
}
