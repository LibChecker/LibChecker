package com.absinthe.libchecker.domain.app.detail.navigation

import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.annotation.STATIC
import com.absinthe.libchecker.domain.app.detail.presentation.DetailTabsUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DetailTabNavigationTest {
  @Test
  fun chromeTracksVisiblePageWhileStaticDestinationWaits() {
    val target = DetailTabNavigation().locate(STATIC, "lib")
    val waiting = DetailTabsUiState(types = listOf(NATIVE, SERVICE), navigation = target)
    assertEquals(NATIVE, waiting.selectedType)
    assertEquals(STATIC, waiting.copy(types = listOf(NATIVE, STATIC, SERVICE)).selectedType)
    assertEquals(STATIC, waiting.navigation.selectedType)
  }

  @Test
  fun entryNormalizesOnlyComponentNamesAndDoesNotReplayAfterSelection() {
    val name = "org.example.Worker"
    val component = DetailTabNavigation.fromReference("org.example", SERVICE, name)
    assertEquals(".Worker", component.pending?.name)
    assertNull(component.select(NATIVE).select(SERVICE).pending)
    assertEquals(name, DetailTabNavigation.fromReference("org.example", NATIVE, name).pending?.name)
  }

  @Test
  fun unavailableEntryCannotHighlightTheFallbackPage() {
    val entry = DetailTabNavigation.fromReference("org.example", SERVICE, "org.example.Worker")
    val resolved = entry.resolve(listOf(NATIVE), staticPending = true)
    assertEquals(NATIVE, resolved.selectedType)
    assertNull(resolved.pending)
    assertSame(resolved, resolved.complete(SERVICE, checkNotNull(entry.pending), true))
  }

  @Test
  fun staticRequestWaitsForDiscoveryAndFallsBackOnlyWhenAbsent() {
    val request = DetailTabNavigation().locate(STATIC, "lib")
    val initial = listOf(NATIVE, SERVICE)
    assertSame(request, request.resolve(initial, staticPending = true))
    assertSame(request, request.resolve(listOf(NATIVE, STATIC, SERVICE), staticPending = false))
    val missing = request.resolve(initial, staticPending = false)
    assertEquals(NATIVE, missing.selectedType)
    assertNull(missing.pending)
  }

  @Test
  fun sameNameReplacementRejectsOldWrongPageAndDuplicateAcknowledgements() {
    val first = DetailTabNavigation().locate(SERVICE, "name")
    val latest = first.locate(SERVICE, "name")
    val request = checkNotNull(latest.pending)
    assertSame(latest, latest.complete(SERVICE, checkNotNull(first.pending), true))
    assertSame(latest, latest.complete(NATIVE, request, true))
    val done = latest.complete(SERVICE, request, true)
    assertNull(done.pending)
    assertEquals(mapOf(SERVICE to "name"), done.highlights)
    assertSame(done, done.complete(SERVICE, request, true))
  }

  @Test
  fun changingTabsCancelsPendingScrollButRetainsOtherHighlights() {
    val initial = DetailTabNavigation(highlights = mapOf(NATIVE to "lib")).locate(SERVICE, "missing")
    assertSame(initial, initial.select(SERVICE))
    assertNull(initial.select(NATIVE).pending)
    val missed = initial.complete(SERVICE, checkNotNull(initial.pending), false)
    assertNull(missed.pending)
    assertEquals(initial.highlights, missed.highlights)
  }
}
