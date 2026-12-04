package com.absinthe.libchecker.ui.base

import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListSearchDelegateTest {
  @Test
  fun `restores retained query and expands search after returning to list`() {
    assertEquals(
      InitialListSearchState(
        query = "aida",
        shouldExpand = true
      ),
      initialListSearchState(
        retainedQuery = "aida",
        toolbarExpanded = false
      )
    )
  }

  @Test
  fun `expanded toolbar keeps the page query`() {
    assertEquals(
      InitialListSearchState(
        query = "chrome",
        shouldExpand = true
      ),
      initialListSearchState(
        retainedQuery = "chrome",
        toolbarExpanded = true
      )
    )
  }

  @Test
  fun `restores empty expanded search`() {
    assertEquals(
      InitialListSearchState(
        query = "",
        shouldExpand = true
      ),
      initialListSearchState(
        retainedQuery = "",
        toolbarExpanded = true
      )
    )
  }

  @Test
  fun `returning from detail suppresses the IME only when search is restored expanded`() {
    assertTrue(
      shouldSuppressImeAfterSearchRestore(
        suppressImeOnNextSearchRestore = true,
        shouldExpand = true
      )
    )
    assertFalse(
      shouldSuppressImeAfterSearchRestore(
        suppressImeOnNextSearchRestore = false,
        shouldExpand = true
      )
    )
    assertFalse(
      shouldSuppressImeAfterSearchRestore(
        suppressImeOnNextSearchRestore = true,
        shouldExpand = false
      )
    )
  }

  @Test
  fun `handles search changes while app list is resumed`() {
    assertTrue(shouldHandleListSearchQueryChange(Lifecycle.State.RESUMED))
  }

  @Test
  fun `ignores search clearing when app list menu is paused`() {
    assertFalse(shouldHandleListSearchQueryChange(Lifecycle.State.STARTED))
  }
}
