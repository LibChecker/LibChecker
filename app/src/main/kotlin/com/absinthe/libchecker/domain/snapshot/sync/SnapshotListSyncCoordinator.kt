package com.absinthe.libchecker.domain.snapshot.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

// All requests and result application run on the owning ViewModel's main dispatcher.
// A cancelled worker must check cancellation after IO before publishing its result.
internal class SnapshotListSyncCoordinator(
  private val scope: CoroutineScope,
  private val compare: suspend (Target) -> Unit,
  private val updatePackage: suspend (String) -> Unit
) {
  data class Target(val timestamp: Long, val clearCache: Boolean = false)

  private val packages = linkedSetOf<String>()
  private var pending: Target? = null
  private var running: Target? = null
  private var worker: Job? = null
  private var draining = false
  private var capturing = false

  val comparing: Boolean get() = pending != null || running != null

  fun refresh(target: Target) {
    pending = target.copy(clearCache = target.clearCache || pending?.clearCache == true || running?.clearCache == true)
    worker?.cancel()
    drain()
  }

  fun changed(packageName: String) {
    packages.add(packageName)
    drain()
  }

  fun pauseForCapture() {
    capturing = true
    worker?.cancel()
  }

  fun resumeAfterCapture(target: Target) {
    capturing = false
    refresh(target)
  }

  private fun drain() {
    if (capturing || draining) return
    draining = true
    scope.launch {
      try {
        while (isActive && !capturing) {
          val target = pending
          val name = packages.firstOrNull()
          if (target == null && name == null) break
          pending = null
          running = target
          if (target == null) packages.remove(name)
          val job = launch(start = CoroutineStart.LAZY) {
            if (target != null) compare(target) else updatePackage(checkNotNull(name))
          }
          worker = job
          job.start()
          job.join()
          if (job.isCancelled && target == null) packages.add(checkNotNull(name))
          worker = null
          running = null
          yield()
        }
      } finally {
        draining = false
      }
    }
  }
}
