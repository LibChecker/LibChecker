package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.utils.dex.DexReadBudget
import com.absinthe.libchecker.utils.dex.MAX_BUFFERED_DEX_BYTES
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Test

class DexReadBudgetTest {
  private val budget = DexReadBudget(10)

  @Test(timeout = 5000)
  fun concurrentReadersShareBytesAndBlockedReadsCanCancel() {
    whileReading(6) {
      budget.Workspace().use { assertEquals(4, it.borrow(4) {}.size) }
      assertBlocked(5)
    }
    assertFullCapacityAvailable()
  }

  @Test(timeout = 5000)
  fun largerSupportedEntriesRunAloneAndFailuresReleaseCapacity() {
    whileReading(11) { assertBlocked(1) }
    assertFailsWith<IOException> {
      budget.Workspace().use {
        it.borrow(10) {}
        throw IOException("damaged archive")
      }
    }
    assertFailsWith<CancellationException> {
      budget.Workspace().use {
        it.borrow(10) { throw CancellationException() }
        error("Cancelled read started")
      }
    }
    assertFullCapacityAvailable()
  }

  @Test(timeout = 5000)
  fun retainedBuffersKeepTheirReservationAndReleaseItBeforeGrowing() {
    budget.Workspace().use { workspace ->
      val first = workspace.borrow(6) {}
      assertSame(first, workspace.borrow(3) {})
      assertBlocked(5)
      budget.Workspace().use { assertEquals(4, it.borrow(4) {}.size) }
      assertTrue(workspace.borrow(8) {}.size >= 8)
      assertBlocked(3)
      assertFailsWith<IOException> { workspace.borrow(-1) {} }
      assertFailsWith<CancellationException> { workspace.borrow(4) { throw CancellationException() } }
      assertBlocked(3)
    }
    assertFullCapacityAvailable()
  }

  @Test(timeout = 5000)
  fun cancelledResizeLeavesNoReservationOrStaleBytes() {
    budget.Workspace().use { workspace ->
      workspace.borrow(6) {}.fill(1)
      whileReading(4) {
        assertFailsWith<CancellationException> { workspace.borrow(7) { throw CancellationException() } }
      }
      assertFullCapacityAvailable()
      assertTrue(workspace.borrow(3) {}.all { it == 0.toByte() })
    }
  }

  @Test(timeout = 5000)
  fun idleBufferHasOneBorrowerAndChargesItsWholeCapacity() {
    val spare = budget.Workspace().use { it.borrow(5) {} }
    budget.Workspace().use { first ->
      assertSame(spare, first.borrow(1) {})
      assertBlocked(6)
      budget.Workspace().use { second ->
        assertTrue(spare !== second.borrow(4) {})
        assertBlocked(2)
      }
    }
    assertFullCapacityAvailable()
  }

  @Test(timeout = 5000)
  fun smallerReadDoesNotWaitForAnOversizedSpareAndCancellationReturnsItsPermit() {
    // A five-byte spare cannot fit alongside the existing seven-byte reservation.
    budget.Workspace().use { owner ->
      val spare = owner.borrow(5) {}
      // Return the spare only after the other reader has started waiting for seven bytes.
      whileReading(7, onWait = owner::close) {
        budget.Workspace().use { assertTrue(spare !== it.borrow(3) {}) }
      }
    }
    budget.Workspace().use { workspace ->
      assertFailsWith<CancellationException> { workspace.borrow(1) { throw CancellationException() } }
      assertFullCapacityAvailable()
    }
  }

  @Test(timeout = 5000)
  fun oversizedEntryKeepsTheCurrentBufferAndItsReservation() {
    budget.Workspace().use { workspace ->
      val buffer = workspace.borrow(6) {}
      assertFailsWith<IOException> { workspace.borrow(MAX_BUFFERED_DEX_BYTES + 1) {} }
      assertSame(buffer, workspace.borrow(6) {})
      assertBlocked(5)
    }
    assertFullCapacityAvailable()
  }

  @Test(timeout = 5000)
  fun interruptedWaitPreservesTheInterruptAndReleasesCapacity() {
    whileReading(10) {
      Thread.currentThread().interrupt()
      try {
        val failure = assertFailsWith<CancellationException> {
          budget.Workspace().use { it.borrow(1) {} }
        }
        assertTrue(failure.cause is InterruptedException)
        assertTrue(Thread.currentThread().isInterrupted)
      } finally {
        Thread.interrupted()
      }
    }
    assertFullCapacityAvailable()
  }

  private fun assertFullCapacityAvailable() {
    budget.Workspace().use { workspace ->
      assertEquals(10, workspace.borrow(10) {}.size)
    }
  }

  private fun assertBlocked(size: Long) {
    var checks = 0
    assertFailsWith<CancellationException> {
      budget.Workspace().use { workspace ->
        workspace.borrow(size) { if (++checks >= 2) throw CancellationException() }
        error("Exceeded budget")
      }
    }
  }

  private fun whileReading(size: Long, onWait: () -> Unit = {}, action: () -> Unit) {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val executor = Executors.newSingleThreadExecutor()
    try {
      val reader = executor.submit {
        budget.Workspace().use { workspace ->
          assertTrue(workspace.borrow(size, onWait).size >= size)
          entered.countDown()
          release.await()
        }
      }
      try {
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        action()
      } finally {
        release.countDown()
      }
      reader.get()
    } finally {
      executor.shutdownNow()
    }
  }
}
