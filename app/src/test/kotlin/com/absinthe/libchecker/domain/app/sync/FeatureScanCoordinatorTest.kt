package com.absinthe.libchecker.domain.app.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureScanCoordinatorTest {
  private var starts = 0
  private var stops = 0
  private var scans = 0

  private fun coordinator(scan: suspend () -> Unit) = FeatureScanCoordinator(
    startMonitoring = { starts++ },
    stopMonitoring = { stops++ },
    scan = {
      scans++
      scan()
    },
    main = Dispatchers.Unconfined,
    io = Dispatchers.Unconfined
  )

  @Test
  fun homeAndChartShareTheScanAndCoalesceRequestsUntilTheLastOwnerLeaves() {
    val finish = CompletableDeferred<Unit>()
    val coordinator = coordinator { finish.await() }
    val home = coordinator.attach()
    coordinator.request()
    val chart = coordinator.attach()
    repeat(20) { coordinator.request() }
    home.close()
    home.close()
    assertEquals(1, starts)
    assertEquals(0, stops)
    assertEquals(1, scans)
    assertTrue(coordinator.isRunning)
    finish.complete(Unit)
    assertEquals(2, scans)
    assertFalse(coordinator.isRunning)
    assertTrue(coordinator.state.value.completed)
    chart.close()
    assertEquals(1, stops)
  }

  @Test
  fun reopeningWaitsForCancelledReadersAndIgnoresTheirCompletion() {
    val old = CompletableDeferred<Unit>()
    val current = CompletableDeferred<Unit>()
    val coordinator = coordinator {
      if (scans == 1) withContext(NonCancellable) { old.await() } else current.await()
    }
    val first = coordinator.attach()
    coordinator.request()
    coordinator.request()
    first.close()
    assertFalse(coordinator.isRunning)
    val second = coordinator.attach()
    coordinator.request()
    assertEquals(1, scans)
    old.complete(Unit)
    assertEquals(2, scans)
    assertTrue(coordinator.isRunning)
    current.complete(Unit)
    assertFalse(coordinator.isRunning)
    assertEquals(2, scans)
    second.close()
  }

  @Test
  fun failedScanStopsLoadingAndCanRetry() {
    val coordinator = coordinator { if (scans == 1) error("Read failed") }
    val home = coordinator.attach()
    coordinator.request()
    assertFalse(coordinator.isRunning)
    coordinator.request()
    assertEquals(2, scans)
    assertTrue(coordinator.state.value.completed)
    home.close()
  }
}
