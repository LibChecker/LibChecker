package com.absinthe.libchecker.domain.app.detail.presentation

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DetailLoadJobsState {
  private val jobs = mutableMapOf<Key, Job>()

  suspend fun awaitCurrentLoads() {
    jobs.values.toList().forEach { it.join() }
  }

  fun cancelAll() {
    jobs.values.forEach { it.cancel() }
    jobs.clear()
  }

  fun cancel(key: Key) {
    jobs[key]?.cancel()
    jobs.remove(key)
  }

  fun <T> launchIfNeeded(
    key: Key,
    scope: CoroutineScope,
    hasData: Boolean,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    load: suspend () -> T,
    publish: suspend (T) -> Unit
  ) {
    val currentJob = jobs[key]
    if (currentJob?.isActive == true || hasData) {
      return
    }
    // Return to the owning scope before publishing. A reset cancels this handoff even
    // when the background package reader itself cannot be interrupted.
    jobs[key] = scope.launch {
      publish(withContext(dispatcher) { load() })
    }
  }

  enum class Key {
    NATIVE_LIBS,
    STATIC_LIBS,
    METADATA,
    PERMISSIONS,
    DEX,
    SIGNATURES,
    COMPONENTS,
    ABILITIES
  }
}
