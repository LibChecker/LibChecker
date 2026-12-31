package com.absinthe.libchecker.domain.snapshot.list.ui

import com.absinthe.libchecker.domain.snapshot.list.model.CaptureState
import com.absinthe.libchecker.domain.snapshot.list.presentation.SnapshotUiState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SnapshotDisplayedChildTest {
  @Test
  fun captureOwnsProgressUntilComparisonResumes() {
    val state = SnapshotUiState(comparing = true, comparisonProgress = 82)
    val starting = state.copy(capture = CaptureState.Starting("request"))
    assertEquals(0, starting.progress)
    val running = state.copy(capture = CaptureState.Running("request", 27))
    assertTrue(running.busy)
    assertEquals(27, running.progress)
    val resumed = running.copy(capture = CaptureState.Finished("request", null))
    assertTrue(resumed.busy)
    assertEquals(82, resumed.progress)
  }

  @Test
  fun `new adapter remains loading after an earlier comparison completed`() {
    assertEquals(
      VF_LOADING,
      resolveSnapshotDisplayedChild(
        isListReady = false,
        isComparingActive = false
      )
    )
  }

  @Test
  fun `ready adapter shows list after comparison completed`() {
    assertEquals(
      VF_LIST,
      resolveSnapshotDisplayedChild(
        isListReady = true,
        isComparingActive = false
      )
    )
  }

  @Test
  fun `active comparison keeps ready adapter loading`() {
    assertEquals(
      VF_LOADING,
      resolveSnapshotDisplayedChild(
        isListReady = true,
        isComparingActive = true
      )
    )
  }
}
