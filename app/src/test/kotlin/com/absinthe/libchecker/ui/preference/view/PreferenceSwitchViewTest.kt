package com.absinthe.libchecker.ui.preference.view

import com.absinthe.libchecker.view.app.withSwitchFallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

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
    val thrown = assertThrows(IllegalArgumentException::class.java) {
      withSwitchFallback({ throw failure }, { error("unexpected fallback") })
    }
    assertSame(failure, thrown)
  }
}
