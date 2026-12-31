package com.absinthe.libchecker.domain.rules

import androidx.annotation.MainThread
import com.absinthe.libchecker.diagnostics.SharedDiagnostics
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/** One source in a settings session. The badge and dialog borrow the same in-flight check. */
class CloudRulesChecks(
  private val scope: CoroutineScope,
  activeVersion: StateFlow<Int?>,
  private val fetch: suspend () -> CloudRulesUpdatePlan?
) {
  private val remoteVersion = MutableStateFlow<Int?>(null)
  private val available = combine(remoteVersion, activeVersion) { remote, active ->
    remote != null && active != null && remote > active
  }

  val badgeVisible = flow {
    coroutineScope {
      launch { check() }
      emitAll(available)
    }
  }

  private class Request(val result: Deferred<CloudRulesUpdatePlan?>) {
    var consumers = 0
  }

  private var pending: Request? = null

  @MainThread
  suspend fun check(): CloudRulesUpdatePlan? {
    val request = pending?.takeIf { it.result.isActive } ?: Request(scope.async { fetchVersion() }).also { pending = it }
    request.consumers++
    try {
      return request.result.await()
    } finally {
      request.consumers--
      if (request.consumers == 0) {
        if (pending === request) pending = null
        request.result.cancel()
      }
    }
  }

  private suspend fun fetchVersion(): CloudRulesUpdatePlan? {
    val plan = runCatching { fetch() }.getOrElseRecoverable { error ->
      SharedDiagnostics.sink?.warn(error, "Could not check for rule updates")
      return null
    }
    currentCoroutineContext().ensureActive()
    remoteVersion.value = plan?.remoteVersion
    return plan
  }
}
