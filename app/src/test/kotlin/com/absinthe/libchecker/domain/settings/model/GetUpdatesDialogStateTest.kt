package com.absinthe.libchecker.domain.settings.model

import kotlin.test.Test
import kotlin.test.assertEquals

class GetUpdatesDialogStateTest {

  @Test
  fun `dialog state keeps ordered update destinations and actions`() {
    val external = listOf(GetUpdatesItem.GITHUB, GetUpdatesItem.GOOGLE_PLAY, GetUpdatesItem.TELEGRAM, GetUpdatesItem.FDROID)
    assertEquals(external, GetUpdatesDialogState.create(false).items)
    assertEquals(external + GetUpdatesItem.IN_APP, GetUpdatesDialogState.create(true).items)
    assertEquals(GetUpdatesAction.OpenUri("https://github.com/LibChecker/LibChecker"), external.first().action)
    assertEquals(GetUpdatesAction.OpenInAppUpdate, GetUpdatesItem.IN_APP.action)
  }
}
