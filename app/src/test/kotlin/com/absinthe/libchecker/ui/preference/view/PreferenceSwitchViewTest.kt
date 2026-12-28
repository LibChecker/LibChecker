package com.absinthe.libchecker.ui.preference.view

import com.absinthe.libchecker.view.app.withSwitchFallback
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class PreferenceSwitchViewTest {
  @Test
  fun `keeps the material switch when inflation succeeds`() {
    assertEquals("material", withSwitchFallback({ "material" }, { error("unexpected fallback") }))
  }

  @Test
  fun `uses the compat switch for direct and wrapped drawable cast failures`() {
    val cast = ClassCastException("AdaptiveIconDrawable cannot be cast to VectorDrawable")
    for (failure in listOf(cast, RuntimeException(RuntimeException(cast)))) {
      assertEquals("compat", withSwitchFallback({ throw failure }, { "compat" }))
    }
  }

  @Test
  fun `propagates unrelated inflation errors`() {
    val failure = IllegalArgumentException("missing theme")
    val thrown = assertFailsWith<IllegalArgumentException> {
      withSwitchFallback({ throw failure }, { error("unexpected fallback") })
    }
    assertSame(failure, thrown)
  }
}
