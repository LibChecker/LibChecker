package com.absinthe.libchecker.domain.home.presentation

import androidx.lifecycle.SavedStateHandle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HomeNavigationStateTest {
  @Test
  fun legacySearchSurvivesRecreationOnlyUntilTheDestinationChanges() {
    val handle = SavedStateHandle(mapOf("page" to 1, "search" to true))
    fun restore() = HomeViewModel({ error("Restoration must not clear the APK cache") }, handle)
    val model = restore()
    assertEquals(HomeDestination.STATISTICS, model.navigation.value.destination)
    model.select(HomeDestination.STATISTICS)
    assertNull(handle.get<Int>("page"))
    assertEquals("STATISTICS", handle.get<String>("destination"))
    assertTrue(restore().navigation.value.restoreSearch)
    model.select(HomeDestination.SNAPSHOT)
    assertEquals(HomeNavigationState(HomeDestination.SNAPSHOT), restore().navigation.value)
  }

  @Test
  fun savedDestinationsSurviveLegacyPageIndicesAndUnknownNames() {
    assertEquals(HomeDestination.STATISTICS, restoreHomeDestination(null, 1))
    assertEquals(HomeDestination.SNAPSHOT, restoreHomeDestination(null, 2))
    assertEquals(HomeDestination.SETTINGS, restoreHomeDestination(null, 3))
    assertEquals(HomeDestination.SNAPSHOT, restoreHomeDestination("SNAPSHOT", 1))
    assertEquals(HomeDestination.APP_LIST, restoreHomeDestination("removed", 99))
  }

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
