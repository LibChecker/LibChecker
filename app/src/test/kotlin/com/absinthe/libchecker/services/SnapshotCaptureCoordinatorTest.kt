package com.absinthe.libchecker.services

import com.absinthe.libchecker.domain.snapshot.list.model.CaptureState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SnapshotCaptureCoordinatorTest {
  @Test
  fun duplicateStartsAndLateCallbacksCannotReplaceNewCapture() {
    val coordinator = SnapshotCaptureCoordinator()
    val first = requireNotNull(coordinator.reserve())
    assertNull(coordinator.reserve())
    assertTrue(coordinator.start(first))
    coordinator.expireLaunch(first)
    assertTrue(coordinator.state.value is CaptureState.Running)
    assertFalse(coordinator.start(first))
    coordinator.finish(first, null)
    val second = requireNotNull(coordinator.reserve())
    assertTrue(coordinator.start(second))
    coordinator.progress(second, 45)
    coordinator.progress(first, 90)
    coordinator.finish(first, 123L)
    assertEquals(CaptureState.Running(second, 45), coordinator.state.value)
    coordinator.finish(second, 456L)
    coordinator.finish(second, null)
    assertEquals(CaptureState.Finished(second, 456L), coordinator.state.value)
  }

  @Test
  fun failedLaunchRejectsDelayedDelivery() {
    val coordinator = SnapshotCaptureCoordinator()
    val id = requireNotNull(coordinator.reserve())
    coordinator.expireLaunch(id)
    assertFalse(coordinator.start(id))
    assertEquals(CaptureState.Finished(id, null), coordinator.state.value)
  }
}
