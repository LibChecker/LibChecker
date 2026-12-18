package com.absinthe.libchecker.utils

import android.content.pm.PackageManager
import com.absinthe.libchecker.data.monitor.connectMonitorBinder
import com.absinthe.libchecker.utils.ShizukuManager.Availability
import org.junit.Assert.assertEquals
import org.junit.Test

class ShizukuManagerTest {

  @Test
  fun `monitor uses the process local Sui binder without contacting the provider`() {
    for (api in listOf(29, 32, 33, 37)) {
      var initialized = false
      connectMonitorBinder(
        api,
        initSui = {
          initialized = true
          true
        },
        requestOfficial = { error("Sui already connected") },
        listen = { error("Sui needs no broadcast") },
        fetch = { error("Sui cannot be obtained from the provider") }
      )
      assertEquals(true, initialized)
    }
  }

  @Test
  fun `legacy monitor subscribes before pulling and rechecks provider on reconnect`() {
    for (api in listOf(29, 32)) {
      var changed: (() -> Unit)? = null
      var reads = 0
      connectMonitorBinder(
        api,
        initSui = { false },
        requestOfficial = { error("Unprotected receiver before API 33") },
        listen = { changed = it },
        fetch = {
          checkNotNull(changed)
          reads++
        }
      )
      assertEquals(1, reads)
      checkNotNull(changed).invoke()
      assertEquals(2, reads)
    }
  }

  @Test
  fun `modern monitor leaves reconnection to the protected official receiver`() {
    var requests = 0
    connectMonitorBinder(
      33,
      initSui = { false },
      requestOfficial = { requests++ },
      listen = { error("Duplicate receiver") },
      fetch = { error("Duplicate provider lookup") }
    )
    assertEquals(1, requests)
  }

  @Test
  fun `active compatible binder reaches permission check without manager package lookup`() {
    val availability = ShizukuManager.getAvailability(
      pingBinder = { true },
      getVersion = { 13 },
      checkSelfPermission = { PackageManager.PERMISSION_DENIED }
    )

    assertEquals(Availability.PermissionDenied, availability)
  }

  @Test
  fun `user service requirement does not raise the minimum for package lookups`() {
    val basic = ShizukuManager.getAvailability({ true }, { 11 }, { PackageManager.PERMISSION_GRANTED })
    val monitor = ShizukuManager.getAvailability({ true }, { 11 }, { error("No prompt for unsupported API") }, minVersion = 12)
    assertEquals(Availability.Available, basic)
    assertEquals(Availability.LowVersion, monitor)
  }

  @Test
  fun `inactive binder does not query version or permission`() {
    val availability = ShizukuManager.getAvailability(
      pingBinder = { false },
      getVersion = { error("Version must not be queried without a binder") },
      checkSelfPermission = { error("Permission must not be queried without a binder") }
    )

    assertEquals(Availability.NotRunning, availability)
  }
}
