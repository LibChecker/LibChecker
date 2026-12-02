package com.absinthe.libchecker.data

import com.absinthe.libchecker.data.InstallMarkerStore.Marker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallMarkerStoreTest {
  @Test
  fun readsInstallationMarkersWrittenByEarlierVersions() {
    val entries = mapOf(
      "FIRST_LAUNCH" to "1570000000000,1570000000001",
      "HARMONY_FIRST_INIT" to 1570000000002L
    )

    assertTrue(Marker.APP_LIST_INITIALIZED.isMarkedIn(entries))
    assertTrue(Marker.HARMONY_INITIALIZED.isMarkedIn(entries))
    assertFalse(Marker.HARMONY_INITIALIZED.isMarkedIn(mapOf("HARMONY_FIRST_INIT" to "")))
    assertTrue(Marker.APP_LIST_INITIALIZED.isMarkedIn(mapOf("FIRST_LAUNCH" to "1570000000004")))
    assertFalse(Marker.APP_LIST_INITIALIZED.isMarkedIn(entries - "FIRST_LAUNCH"))
  }
}
