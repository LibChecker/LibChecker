package com.absinthe.libchecker.domain.home.recent

import com.absinthe.libchecker.annotation.NATIVE
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.utils.persistedJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RecentVisitTest {
  @Test
  fun restoredDestinationsIgnoreChangingLabelsAndMembershipButKeepCategory() {
    val app = persistedJson.decodeFromString<RecentVisit>("""{"name":"example"}""")
    val library = persistedJson.decodeFromString<RecentVisit>("""{"name":"example","type":0,"label":"Old","referredList":["a","b"]}""")
    assertFalse(app.isLibrary)
    assertTrue(library.isLibrary)
    assertEquals(NATIVE, library.type)
    assertTrue(library.sameDestination(library.copy(label = "New", referredList = listOf("c"))))
    assertFalse(library.sameDestination(app))
    assertFalse(library.sameDestination(library.copy(type = SERVICE)))
    assertFalse(library.sameDestination(library.copy(name = "another")))
  }
}
