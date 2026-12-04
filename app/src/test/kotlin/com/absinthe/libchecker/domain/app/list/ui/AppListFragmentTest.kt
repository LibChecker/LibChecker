package com.absinthe.libchecker.domain.app.list.ui

import com.absinthe.libchecker.constant.options.AdvancedOptions
import com.absinthe.libchecker.domain.app.list.presentation.AppListLight
import com.absinthe.libchecker.domain.app.list.presentation.appListLight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppListFragmentTest {

  @Test
  fun `install light requires a new leading app and a scrolled viewport`() {
    assertEquals(AppListLight.Install("new"), appListLight("new", true, emptyList(), 4..9))
    assertEquals(null, appListLight("new", false, emptyList(), 0..5))
    assertEquals(null, appListLight(null, true, emptyList(), 4..9))
  }

  @Test
  fun `offscreen removals use the old viewport and visible rows keep their particle effect`() {
    assertEquals(AppListLight.Removal.TOP, appListLight(null, true, listOf(3), 4..9))
    assertEquals(AppListLight.Removal.BOTTOM, appListLight(null, false, listOf(6), 0..5))
    assertEquals(null, appListLight(null, true, listOf(4, 9), 4..9))
  }

  @Test
  fun `returning to top only signals removals below the viewport`() {
    assertFalse(AppListLight.Install("new").shouldPlay(returningToTop = true))
    assertFalse(AppListLight.Removal.TOP.shouldPlay(returningToTop = true))
    assertTrue(AppListLight.Removal.BOTTOM.shouldPlay(returningToTop = true))
    assertTrue(AppListLight.Install("new").shouldPlay(returningToTop = false))
    assertEquals(null, appListLight("new", true, listOf(0), IntRange.EMPTY))
  }

  @Test
  fun `clearing search returns restored app list to top`() {
    assertTrue(
      shouldReturnAppListTopAfterSearch(
        previousQuery = "壁纸",
        newQuery = ""
      )
    )
  }

  @Test
  fun `typing search returns filtered app list to top`() {
    assertTrue(
      shouldReturnAppListTopAfterSearch(
        previousQuery = "壁",
        newQuery = "壁纸"
      )
    )
  }

  @Test
  fun `advanced filtering and sorting return app list to top`() {
    assertTrue(shouldReturnAppListTopAfterAdvancedMenuChange(AdvancedOptions.SHOW_SYSTEM_APPS))
    assertTrue(
      shouldReturnAppListTopAfterAdvancedMenuChange(
        AdvancedOptions.SORT_BY_NAME or AdvancedOptions.SORT_BY_UPDATE_TIME
      )
    )
  }

  @Test
  fun `advanced presentation changes preserve app list position`() {
    assertFalse(shouldReturnAppListTopAfterAdvancedMenuChange(AdvancedOptions.SHOW_TARGET_API))
    assertFalse(shouldReturnAppListTopAfterAdvancedMenuChange(0))
  }
}
