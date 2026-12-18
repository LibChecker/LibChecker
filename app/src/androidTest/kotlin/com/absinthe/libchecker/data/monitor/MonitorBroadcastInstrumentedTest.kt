package com.absinthe.libchecker.data.monitor

import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.absinthe.libchecker.R
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.services.ComponentMonitorService
import com.absinthe.libchecker.services.expireUntouchableActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@SdkSuppress(minSdkVersion = 29)
class MonitorBroadcastInstrumentedTest {
  @Test
  fun onlyUntouchableActivityCardsExpireAndReplacementsCancelTheOldTimeout() = runBlocking {
    assertNull(expireUntouchableActivity(SERVICE) { error("Services already expire") })
    val previous = expireUntouchableActivity(ACTIVITY) { error("Replaced card expired") }
    if (Build.VERSION.SDK_INT >= 30) {
      assertNull(previous)
    } else {
      checkNotNull(previous).cancel()
      var expired = false
      val current = checkNotNull(expireUntouchableActivity(ACTIVITY) { expired = true })
      withTimeout(6000) { current.join() }
      assertTrue(expired)
    }
  }

  @Test
  fun statusQueryReceivesReplyThroughRegisteredReceivers() = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val expected = R.string.component_monitor_starting
    val receiver = context.listenForMonitorRequests(
      report = { context.reportMonitorState(expected) },
      update = { error("Unexpected rule refresh") },
      screenChanged = {}
    )
    try {
      val actual = withTimeout(5000) {
        ComponentMonitorService.status(context).filterNotNull().first()
      }
      assertEquals(expected, actual)
    } finally {
      context.unregisterReceiver(receiver)
    }
  }

  @Test
  fun catalogRefreshRescansAnUnchangedTargetWithoutAnotherForegroundEvent() {
    val thread = HandlerThread("Catalog refresh").apply { start() }
    try {
      val initial = CountDownLatch(2)
      val refreshed = CountDownLatch(1)
      val maps = NativeMaps(
        processes = {
          if (initial.count > 0) initial.countDown() else refreshed.countDown()
          emptyList()
        },
        emit = {},
        handler = Handler(thread.looper)
      )
      maps.foreground("sample", 0)
      assertTrue(initial.await(5, TimeUnit.SECONDS))
      maps.rulesChanged()
      assertTrue(refreshed.await(5, TimeUnit.SECONDS))
    } finally {
      thread.quit()
    }
  }

  @Test
  fun screenAndUserChangesRecheckVisibilityWithoutReloadingRules() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    var checks = 0
    val receiver = context.listenForMonitorRequests(
      report = { error("Unexpected status query") },
      update = { error("Unexpected rule refresh") },
      screenChanged = { checks++ }
    )
    try {
      // These protected broadcasts cannot be sent by the test application.
      for (action in listOf(Intent.ACTION_SCREEN_OFF, Intent.ACTION_USER_BACKGROUND, Intent.ACTION_USER_FOREGROUND, Intent.ACTION_USER_PRESENT)) {
        receiver.onReceive(context, Intent(action))
      }
      assertEquals(4, checks)
    } finally {
      context.unregisterReceiver(receiver)
    }
  }
}
