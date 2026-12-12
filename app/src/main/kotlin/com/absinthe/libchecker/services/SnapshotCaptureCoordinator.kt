package com.absinthe.libchecker.services

import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotHistoryProtection
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal sealed interface CaptureState {
  data object Idle : CaptureState

  sealed interface Active : CaptureState {
    val requestId: String
  }

  data class Starting(override val requestId: String) : Active

  data class Running(override val requestId: String, val percent: Int) : Active

  data class Finished(val requestId: String, val timestamp: Long?, val protection: SnapshotHistoryProtection? = null) : CaptureState
}

internal class SnapshotCaptureCoordinator {
  companion object {
    val process = SnapshotCaptureCoordinator()
  }

  private val mutableState = MutableStateFlow<CaptureState>(CaptureState.Idle)
  val state = mutableState.asStateFlow()

  fun reserve(): String? {
    val id = UUID.randomUUID().toString()
    while (true) {
      val previous = state.value
      if (previous is CaptureState.Active) return null
      if (mutableState.compareAndSet(previous, CaptureState.Starting(id))) return id
    }
  }

  fun expireLaunch(id: String) {
    mutableState.compareAndSet(CaptureState.Starting(id), CaptureState.Finished(id, null))
  }

  fun start(id: String): Boolean = mutableState.compareAndSet(CaptureState.Starting(id), CaptureState.Running(id, 0))

  fun progress(id: String, percent: Int) {
    mutableState.update { current ->
      if (current is CaptureState.Running && current.requestId == id) {
        current.copy(percent = percent.coerceIn(current.percent, 100))
      } else {
        current
      }
    }
  }

  fun finish(id: String, timestamp: Long?, protection: SnapshotHistoryProtection? = null) {
    mutableState.update { current ->
      if (current is CaptureState.Active && current.requestId == id) {
        CaptureState.Finished(id, timestamp, protection.takeIf { timestamp == null })
      } else {
        current
      }
    }
  }
}
