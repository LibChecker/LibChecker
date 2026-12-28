package com.absinthe.libchecker.domain.app.detail.model

import kotlin.test.Test
import kotlin.test.assertEquals

class DetailItemDescriptionTest {

  @Test
  fun buildsDescriptionFromVisibleTextParts() {
    assertEquals(
      "Label, content",
      buildDetailItemDescription(
        "Label",
        "content"
      )
    )
  }

  @Test
  fun skipsBlankDescriptionParts() {
    assertEquals(
      "Label",
      buildDetailItemDescription(
        "Label",
        "",
        " ",
        null
      )
    )
  }
}
