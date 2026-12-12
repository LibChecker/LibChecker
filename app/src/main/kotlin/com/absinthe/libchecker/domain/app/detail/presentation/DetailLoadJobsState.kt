package com.absinthe.libchecker.domain.app.detail.presentation

import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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

  // A partial read has both: match available rows now and retry only the missing
  // inputs on the next request. Never cancel a pending read for a rule change.
  private val readers = mutableMapOf<Key, (CoroutineScope) -> Unit>()
  private val matchers = mutableMapOf<Key, (CoroutineScope) -> Unit>()

  suspend fun awaitCurrentLoads() {
    while (jobs.values.any { it.isActive }) jobs.values.toList().forEach { it.join() }
  }

  fun cancelAll() {
    jobs.values.forEach { it.cancel() }
    jobs.clear()
    readers.clear()
    matchers.clear()
    errors.value = emptySet()
  }

  fun cancel(key: Key) {
    jobs[key]?.cancel()
    jobs.remove(key)
    readers.remove(key)
    matchers.remove(key)
    errors.value -= key
  }

  fun refreshRules(scope: CoroutineScope) {
    matchers.forEach { (key, match) ->
      jobs[key]?.cancel()
      if (key !in readers) match(scope)
    }
    readers.values.toList().forEach { it(scope) }
  }

  internal fun <E, T> readAndMatch(
    key: Key,
    scope: CoroutineScope,
    hasData: Boolean,
    read: suspend (E?) -> E,
    complete: (E) -> Boolean = { true },
    match: suspend (E) -> T,
    publish: suspend (T) -> Unit
  ) {
    if (jobs[key]?.isActive == true) return
    readers[key]?.let { return it(scope) }
    if (hasData && key !in errors.value) return
    val retry = matchers[key]
    if (retry != null) {
      retry(scope)
      return
    }
    var partial: E? = null
    val attempt = { owner: CoroutineScope ->
      matchers.remove(key)
      launchIfNeeded(key, owner, false, load = { read(partial) }) { evidence ->
        if (complete(evidence)) readers.remove(key) else partial = evidence
        matchRules(key, owner, false, { match(evidence) }, publish)
      }
    }
    readers[key] = attempt
    attempt(scope)
  }

  internal fun <T> matchRules(
    key: Key,
    scope: CoroutineScope,
    hasData: Boolean,
    match: suspend () -> T,
    publish: suspend (T) -> Unit
  ) {
    val rematch = { owner: CoroutineScope -> start(key, owner, Dispatchers.IO, match, publish) }
    matchers[key] = rematch
    if (!hasData) rematch(scope)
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
    start(key, scope, dispatcher, load, publish)
  }

  private fun <T> start(
    key: Key,
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher,
    load: suspend () -> T,
    publish: suspend (T) -> Unit
  ) {
    // Return to the owning scope before publishing. A reset cancels this handoff even
    // when the background package reader itself cannot be interrupted.
    errors.value -= key
    val job = scope.launch(start = CoroutineStart.LAZY) {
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
    jobs[key] = job
    job.start()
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
