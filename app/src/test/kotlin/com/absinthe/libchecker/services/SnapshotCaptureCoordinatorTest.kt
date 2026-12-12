package com.absinthe.libchecker.services

import com.absinthe.libchecker.domain.snapshot.list.model.SnapshotHistoryProtection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
  fun aCommittedTimestampWinsOverFailureAdviceAndStaleFinishes() {
    val coordinator = SnapshotCaptureCoordinator()
    val reason = SnapshotHistoryProtection(limitExceeded = false, keepPrevious = true, increaseRetention = false)
    val first = requireNotNull(coordinator.reserve())
    coordinator.finish(first, null, reason)
    assertEquals(CaptureState.Finished(first, null, reason), coordinator.state.value)
    val second = requireNotNull(coordinator.reserve())
    coordinator.finish(first, null, reason)
    coordinator.finish(second, 12L, reason)
    assertEquals(CaptureState.Finished(second, 12L), coordinator.state.value)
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
