package com.absinthe.libchecker.domain.snapshot.track.model

import kotlin.test.Test
import kotlin.test.assertEquals

class TrackedAppListItemDescriptionTest {

  @Test
  fun joinsLabelAndPackageName() {
    assertEquals(
      "LibChecker, com.absinthe.libchecker",
      buildTrackedAppListItemDescription(
        label = "LibChecker",
        packageName = "com.absinthe.libchecker"
      )
    )
  }

  @Test
  fun skipsBlankParts() {
    assertEquals(
      "com.absinthe.libchecker",
      buildTrackedAppListItemDescription(
        label = " ",
        packageName = "com.absinthe.libchecker"
      )
    )
  }
}
