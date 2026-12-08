package com.absinthe.libchecker.domain.app.detail.presentation

import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class DetailLoadJobsState(private val onFailure: (Key, Exception) -> Unit = { _, error -> throw error }) {
  private val errors = MutableStateFlow<Set<Key>>(emptySet())
  val failures = errors.asStateFlow()
  private val jobs = mutableMapOf<Key, Job>()

  suspend fun awaitCurrentLoads() {
    jobs.values.toList().forEach { it.join() }
  }

  fun cancelAll() {
    jobs.values.forEach { it.cancel() }
    jobs.clear()
    errors.value = emptySet()
  }

  fun cancel(key: Key) {
    jobs[key]?.cancel()
    jobs.remove(key)
    errors.value -= key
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
    errors.value -= key
    jobs[key] = scope.launch {
      val result = runCatching {
        withContext(dispatcher) { load() }
      }.getOrElseRecoverable { e ->
        coroutineContext.ensureActive()
        errors.value += key
        onFailure(key, e)
        return@launch
      }
      coroutineContext.ensureActive()
      publish(result)
    }
  }

  enum class Key {
    NATIVE_LIBS,
    NATIVE_CHIPS,
    STATIC_LIBS,
    METADATA,
    PERMISSIONS,
    DEX,
    SIGNATURES,
    COMPONENTS,
    ABILITIES
  }
}
