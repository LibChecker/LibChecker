package com.absinthe.libchecker.domain.app.sync

import androidx.annotation.MainThread
import com.absinthe.libchecker.diagnostics.SharedDiagnostics
import com.absinthe.libchecker.domain.app.repository.FeatureInitializationRepository
import com.absinthe.libchecker.domain.app.repository.FeatureInitializationState
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Home and chart ViewModels share one monitoring lifetime across configuration changes.
class FeatureScanCoordinator(
  private val startMonitoring: (CoroutineScope) -> Unit,
  private val stopMonitoring: () -> Unit,
  private val scan: suspend () -> Unit,
  private val main: CoroutineDispatcher = Dispatchers.Main.immediate,
  private val io: CoroutineDispatcher = Dispatchers.IO
) : FeatureInitializationRepository {
  private val status = MutableStateFlow(FeatureInitializationState(running = false, completed = false))
  override val state = status.asStateFlow()
  override val isRunning get() = status.value.running
  private var owners = 0
  private var scope: CoroutineScope? = null
  private var pending = false

  // A blocking reader may outlive the last owner. Serialize it with the next session.
  private val writer = Mutex()

  @MainThread
  fun attach(): AutoCloseable {
    if (owners++ == 0) {
      scope = CoroutineScope(SupervisorJob() + main).also(startMonitoring)
    }
    var closed = false
    return AutoCloseable {
      if (!closed) {
        closed = true
        if (--owners == 0) {
          val previous = scope
          scope = null
          pending = false
          stopMonitoring()
          previous?.cancel()
          status.value = FeatureInitializationState(running = false, completed = false)
        }
      }
    }
  }

  @MainThread
  fun request() {
    val session = scope ?: return
    if (isRunning) {
      pending = true
      return
    }
    status.value = FeatureInitializationState(running = true, completed = false)
    session.launch {
      try {
        do {
          pending = false
          runCatching {
            withContext(io) { writer.withLock { scan() } }
          }.getOrElseRecoverable { SharedDiagnostics.sink?.warn(it, "Feature initialization failed") }
        } while (isActive && pending)
      } finally {
        if (scope === session) status.value = FeatureInitializationState(running = false, completed = true)
      }
    }
  }
}
