package com.absinthe.libchecker.domain.snapshot.list.model

internal sealed interface CaptureState {
  data object Idle : CaptureState

  sealed interface Active : CaptureState {
    val requestId: String
  }

  data class Starting(override val requestId: String) : Active

  data class Running(override val requestId: String, val percent: Int) : Active

  data class Finished(val requestId: String, val timestamp: Long?) : CaptureState
}
