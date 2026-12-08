package com.absinthe.libchecker.domain.snapshot.list.capture

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SnapshotCaptureBaselineTest {
  @get:Rule
  val temp = TemporaryFolder()

  @Test
  fun canceledCaptureCannotBeReusedEvenWhenRetryingTheSameTimestamp() = runBlocking {
    val file = File(temp.root, "baseline")
    val baseline = SnapshotCaptureBaseline(file)
    baseline.capture(10) {}
    val interrupted = launch(start = CoroutineStart.UNDISPATCHED) {
      baseline.capture(10) { previous ->
        assertEquals(10L, previous)
        awaitCancellation()
      }
    }
    interrupted.cancelAndJoin()
    SnapshotCaptureBaseline(file).capture(10) { previous -> assertNull(previous) }
    baseline.capture(20) { previous -> assertEquals(10L, previous) }
  }

  @Test
  fun interruptedNewTimestampRetainsPreviousLocalBaseline() = runBlocking {
    val file = File(temp.root, "baseline")
    val baseline = SnapshotCaptureBaseline(file)
    baseline.capture(10) {}
    val interrupted = launch(start = CoroutineStart.UNDISPATCHED) {
      baseline.capture(20) { awaitCancellation() }
    }
    interrupted.cancelAndJoin()
    SnapshotCaptureBaseline(file).capture(20) { previous -> assertEquals(10L, previous) }
  }

  @Test
  fun restoreWaitsForCaptureAndInvalidatesItsResultBeforeNextCapture() = runBlocking {
    val baseline = SnapshotCaptureBaseline(File(temp.root, "baseline"))
    val finish = CompletableDeferred<Unit>()
    val capture = launch(start = CoroutineStart.UNDISPATCHED) {
      baseline.capture(10) { finish.await() }
    }
    val restore = async(start = CoroutineStart.UNDISPATCHED) { baseline.restore {} }
    val next = async(start = CoroutineStart.UNDISPATCHED) { baseline.capture(20) { it } }
    assertFalse(restore.isCompleted)
    assertFalse(next.isCompleted)
    finish.complete(Unit)
    capture.join()
    restore.await()
    assertNull(next.await())
  }
}
