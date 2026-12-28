package com.absinthe.libchecker.domain.snapshot.detail.model

import kotlin.test.Test
import kotlin.test.assertEquals

class SnapshotDetailReportSectionTextTest {

  @Test
  fun wrapsSectionTitleInBrackets() {
    assertEquals(
      "[Services]\n",
      buildSnapshotDetailReportSectionText("Services")
    )
  }
}
