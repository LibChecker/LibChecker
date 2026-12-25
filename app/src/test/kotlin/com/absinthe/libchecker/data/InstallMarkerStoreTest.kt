package com.absinthe.libchecker.data

import com.absinthe.libchecker.data.InstallMarkerStore.Marker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallMarkerStoreTest {
  @Test
  fun readsInstallationMarkersWrittenByEarlierVersions() {
    val entries = mapOf(
      "FIRST_LAUNCH" to "1570000000000,1570000000001"
    )

    assertTrue(Marker.APP_LIST_INITIALIZED.isMarkedIn(entries))
    assertTrue(Marker.APP_LIST_INITIALIZED.isMarkedIn(mapOf("FIRST_LAUNCH" to 1570000000002L)))
    assertFalse(Marker.APP_LIST_INITIALIZED.isMarkedIn(mapOf("FIRST_LAUNCH" to "")))
    assertTrue(Marker.APP_LIST_INITIALIZED.isMarkedIn(mapOf("FIRST_LAUNCH" to "1570000000004")))
    assertFalse(Marker.APP_LIST_INITIALIZED.isMarkedIn(entries - "FIRST_LAUNCH"))
  }
}
