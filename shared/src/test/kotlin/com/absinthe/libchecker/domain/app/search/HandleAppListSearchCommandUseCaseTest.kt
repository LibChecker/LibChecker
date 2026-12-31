package com.absinthe.libchecker.domain.app.search

import com.absinthe.libchecker.domain.app.list.export.ExportAppListUseCase
import com.absinthe.libchecker.domain.app.search.HandleAppListSearchCommandUseCase.Result
import com.absinthe.libchecker.domain.settings.repository.DeveloperSettingsRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HandleAppListSearchCommandUseCaseTest {
  @Test
  fun onlyExactExportCommandsRequestHostTimeFormatting() {
    val settings = object : DeveloperSettingsRepository {
      override var debugMode = false
    }
    val formatted = mutableListOf<Long>()
    val command = HandleAppListSearchCommandUseCase(settings) {
      formatted.add(it)
      "local-$it"
    }
    assertEquals(Result.None, command("/dumpAppsInfoMd "))
    assertEquals(Result.DebugModeEnabled, command("/debugmode"))
    assertTrue(settings.debugMode)
    assertEquals(Result.UserModeEnabled, command("/usermode"))
    assertFalse(settings.debugMode)
    assertTrue(formatted.isEmpty())
    assertEquals(Result.DumpAppsInfo(ExportAppListUseCase.Format.Markdown, "LibChecker-Dump-Apps-Info-local-42.md"), command("/dumpAppsInfoMd", 42))
    assertEquals(Result.DumpAppsInfo(ExportAppListUseCase.Format.PlainText, "LibChecker-Dump-Apps-Info-local-43.txt"), command("/dumpAppsInfoTxt", 43))
    assertEquals(listOf(42L, 43L), formatted)
  }
}
