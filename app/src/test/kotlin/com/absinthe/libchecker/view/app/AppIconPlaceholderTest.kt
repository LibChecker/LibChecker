package com.absinthe.libchecker.view.app

import kotlin.test.Test
import kotlin.test.assertTrue

class AppIconPlaceholderTest {

  @Test
  fun `placeholder resource id is resolved at runtime`() {
    assertTrue(AppIconPlaceholder.resourceId != 0, message = "Adaptive icon placeholder resource must not be the unresolved zero ID")
  }
}
