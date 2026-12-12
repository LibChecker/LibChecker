package com.absinthe.libchecker.domain.app.buildmetadata

import com.absinthe.libchecker.utils.dex.DexReadBudget
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DexReadBudgetTest {
  private val budget = DexReadBudget(10)

  @Test(timeout = 5000)
  fun concurrentReadersShareBytesAndBlockedReadsCanCancel() {
    whileReading(6) {
      budget.withEntry(4, {}) {}
      assertBlocked(5)
    }
    budget.withEntry(10, {}) {}
  }

  @Test(timeout = 5000)
  fun largerSupportedEntriesRunAloneAndFailuresReleaseCapacity() {
    whileReading(11) { assertBlocked(1) }
    assertThrows(IOException::class.java) {
      budget.withEntry(10, {}) { throw IOException("damaged archive") }
    }
    assertThrows(CancellationException::class.java) {
      budget.withEntry(10, { throw CancellationException() }) { error("Cancelled read started") }
    }
    budget.withEntry(10, {}) {}
  }

  private fun assertBlocked(size: Long) {
    var checks = 0
    assertThrows(CancellationException::class.java) {
      budget.withEntry(size, { if (++checks >= 2) throw CancellationException() }) {
        error("Exceeded budget")
      }
    }
  }

  private fun whileReading(size: Long, action: () -> Unit) {
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val executor = Executors.newSingleThreadExecutor()
    try {
      val reader = executor.submit {
        budget.withEntry(size, {}) {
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
