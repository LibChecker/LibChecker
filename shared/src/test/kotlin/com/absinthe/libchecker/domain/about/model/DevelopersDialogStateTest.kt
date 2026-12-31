package com.absinthe.libchecker.domain.about.model

import com.absinthe.libchecker.utils.persistedJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class DevelopersDialogStateTest {
  @Test
  fun cachedProfilePreservesTheOriginalJsonKeys() {
    val stored = """{"name":"Contributor","desc":"Maintainer","github":"https://github.com/example","avatarUrl":"https://example.org/avatar"}"""
    val profile = persistedJson.decodeFromString<CachedDeveloperInfo>(stored)
    assertEquals("Contributor", profile.name)
    assertEquals("Maintainer", profile.desc)
    assertEquals("https://github.com/example", profile.github)
    assertEquals("https://example.org/avatar", profile.avatarUrl)
    assertEquals(stored, persistedJson.encodeToString(profile))
  }

  @Test
  fun `content state carries developer rows and profile action`() {
    val developer = DeveloperInfo(
      name = "Absinthe",
      desc = "Maintainer",
      github = "https://github.com/zhaobozhen",
      avatarUrl = "https://avatars.githubusercontent.com/u/25247117"
    )

    val state = DevelopersDialogState.Content(listOf(developer))

    assertEquals(listOf(developer), state.items)
    assertEquals(
      DevelopersDialogAction.OpenProfile(developer.github),
      developer.toDevelopersDialogAction()
    )
  }

  @Test
  fun `loading state is a stable render state`() {
    assertSame(DevelopersDialogState.Loading, DevelopersDialogState.Loading)
  }
}
