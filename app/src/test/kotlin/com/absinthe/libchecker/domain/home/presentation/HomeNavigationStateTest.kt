package com.absinthe.libchecker.domain.home.presentation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeNavigationStateTest {
  @Test
  fun restoringSamePageKeepsSearchButSwitchingDoesNot() {
    val state = HomeNavigationState(HomeDestination.STATISTICS, restoreSearch = true)
    assertTrue(state.select(HomeDestination.STATISTICS).restoreSearch)
    assertFalse(state.select(HomeDestination.APP_LIST).select(HomeDestination.STATISTICS).restoreSearch)
  }

  @Test
  fun leavingAboutRestoresNavigationAndReturnsSettingsToRoot() {
    val state = HomeNavigationState(HomeDestination.SETTINGS, SettingsSubpage.ABOUT)
    assertFalse(state.showBottomNavigation)
    val next = state.select(HomeDestination.SNAPSHOT)
    assertTrue(next.showBottomNavigation)
    assertEquals(null, next.select(HomeDestination.SETTINGS).subpage)
  }
}
