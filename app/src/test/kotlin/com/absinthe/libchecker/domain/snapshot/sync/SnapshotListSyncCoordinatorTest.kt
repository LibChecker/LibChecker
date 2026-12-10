package com.absinthe.libchecker.domain.snapshot.sync

import com.absinthe.libchecker.domain.snapshot.sync.SnapshotListSyncCoordinator.Target
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class SnapshotListSyncCoordinatorTest {
  @Test
  fun latestComparisonWinsAndRepeatedPackageEventsRunOnceAgainstIt() = runBlocking {
    val started = CompletableDeferred<Unit>()
    val done = CompletableDeferred<Unit>()
    val events = mutableListOf<String>()
    val sync = SnapshotListSyncCoordinator(this, { target ->
      events.add("compare ${target.timestamp}")
      if (target.timestamp == 1L) {
        started.complete(Unit)
        awaitCancellation()
      }
    }, { name ->
      events.addAll(name)
      done.complete(Unit)
    })
    sync.refresh(Target(1))
    withTimeout(5000) { started.await() }
    repeat(10) { sync.changed(listOf("app")) }
    sync.refresh(Target(2))
    sync.refresh(Target(3))
    withTimeout(5000) { done.await() }
    assertEquals(listOf("compare 1", "compare 3", "app"), events)
  }

  @Test
  fun interruptedPackageIsRetriedAfterCaptureEvenWhenSelectionDidNotChange() = runBlocking {
    val started = CompletableDeferred<Unit>()
    val done = CompletableDeferred<Unit>()
    val events = mutableListOf<String>()
    val sync = SnapshotListSyncCoordinator(this, { events.add("refresh") }, { name ->
      events.addAll(name)
      if (started.complete(Unit)) awaitCancellation()
      done.complete(Unit)
    })
    sync.changed(listOf("app"))
    withTimeout(5000) { started.await() }
    sync.pauseForCapture()
    sync.resumeAfterCapture(Target(1))
    withTimeout(5000) { done.await() }
    assertEquals(listOf("app", "refresh", "app"), events)
  }
}
