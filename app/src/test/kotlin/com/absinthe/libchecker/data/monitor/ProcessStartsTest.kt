package com.absinthe.libchecker.data.monitor

import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProcessStartsTest {
  private fun parseProcessStart(line: String, since: Long) = NativeLoads(since).recordStart(line)

  private fun line(type: String, name: String) = "  1760000001.251 1878 2366 I am_proc_start: [10,4311,1010988,app:remote,$type,$name]"

  @Test
  fun recognizesHostingComponentsAndProfiles() {
    assertEquals(ProcessStart("app/.Push", 10, RECEIVER), parseProcessStart(line("broadcast", "{app/.Push}"), 0))
    assertEquals(ProcessStart("app/sdk.Init", 10, PROVIDER), parseProcessStart(line("content provider", "app/sdk.Init"), 0))
    for (type in listOf("service", "bound-service", "started-service")) {
      assertEquals(ProcessStart("app/sdk.Sync", 10, SERVICE), parseProcessStart(line(type, "{app/sdk.Sync:0}"), 0))
    }
  }

  @Test
  fun profileComponentsDoNotRequireReadingForeignProcessMetadata() {
    val loads = NativeLoads(0, user = 0) { error("Unexpected cross-profile procfs read") }
    val event = line("service", "{app/.Sync}").replace(" 1878 ", " 1000 1878 ")
    assertEquals(ProcessStart("app/.Sync", 10, SERVICE), loads.recordStart(event))
    assertNull(loads.resolve(1010988, 4311, 1760000002000, "liba.so"))
  }

  @Test
  fun trustedStartUpdatesTheOwnerAndDeliversTheHostingComponentTogether() {
    val loads = NativeLoads(0)
    val event = line("service", "{app/.Sync}")
    val load = "1760000002.252 1010988 4311 4321 D nativeloader: Load liba.so using class loader ns: ok"
    assertEquals(ProcessStart("app/.Sync", 10, SERVICE), loads.recordStart(event))
    assertNull(loads.parse(load)?.packageHint)
    assertNull(loads.recordStart(event.replace("1878", "10123 1878")))
    assertNull(loads.parse(load)?.packageHint)
    assertEquals(ProcessStart("app/.Sync", 10, SERVICE), loads.recordStart(event.replace("1878", "system 1878")))
    assertEquals("app", loads.parse(load)?.packageHint)
  }

  @Test
  fun ignoresHistoryOtherReasonsAndMalformedRecords() {
    assertNull(parseProcessStart(line("broadcast", "{app/.Push}"), 1760000001252))
    assertNull(parseProcessStart(line("activity", "{app/.Ui}"), 0))
    assertNull(parseProcessStart(line("broadcast", "app"), 0))
    assertNull(parseProcessStart(line("service", "{app/}"), 0))
    assertNull(parseProcessStart(line("service", "{app/sdk.Sync}").dropLast(2), 0))
    assertNull(parseProcessStart("--------- beginning of events", 0))
  }
}
