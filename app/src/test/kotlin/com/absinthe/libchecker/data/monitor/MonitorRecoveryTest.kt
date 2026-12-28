package com.absinthe.libchecker.data.monitor

import android.app.ApplicationExitInfo
import com.absinthe.libchecker.BuildConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MonitorRecoveryTest {
  @Test
  fun onlyTheLinkedMonitorCanTriggerRecovery() {
    val app = BuildConfig.APPLICATION_ID
    val monitor = "$app:monitor"
    assertFalse(matchesMonitorExit(42, 100, 43, app, 120))
    assertFalse(matchesMonitorExit(42, 100, 42, app, 120))
    assertFalse(matchesMonitorExit(42, 100, 43, monitor, 120))
    assertFalse(matchesMonitorExit(42, 100, 42, monitor, 99))
    assertFalse(matchesMonitorExit(0, 100, 0, monitor, 110))
    assertTrue(matchesMonitorExit(42, 100, 42, monitor, 110))
  }

  @Test
  fun acceptsBothLowMemoryReportsAndHonorKillSignals() {
    assertTrue(recoverableExit(ApplicationExitInfo.REASON_LOW_MEMORY, 0))
    assertTrue(recoverableExit(ApplicationExitInfo.REASON_SIGNALED, 9))
  }

  @Test
  fun neverRevivesAUserStopOrCrashEvenWithTheSameExitStatus() {
    assertFalse(recoverableExit(ApplicationExitInfo.REASON_USER_REQUESTED, 9))
    assertFalse(recoverableExit(ApplicationExitInfo.REASON_PERMISSION_CHANGE, 9))
    assertFalse(recoverableExit(ApplicationExitInfo.REASON_CRASH, 9))
    assertFalse(recoverableExit(ApplicationExitInfo.REASON_UNKNOWN, 9))
    assertFalse(recoverableExit(ApplicationExitInfo.REASON_SIGNALED, 11))
  }
}
