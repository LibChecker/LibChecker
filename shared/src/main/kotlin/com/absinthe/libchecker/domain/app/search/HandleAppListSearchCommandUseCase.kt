package com.absinthe.libchecker.domain.app.search

import com.absinthe.libchecker.constant.AppListCommands
import com.absinthe.libchecker.domain.app.list.export.ExportAppListUseCase
import com.absinthe.libchecker.domain.settings.repository.DeveloperSettingsRepository
import kotlin.time.Clock

class HandleAppListSearchCommandUseCase(
  private val developerSettingsRepository: DeveloperSettingsRepository,
  private val formatAppListTime: (Long) -> String
) {

  operator fun invoke(
    query: String,
    timestampMillis: Long = Clock.System.now().toEpochMilliseconds()
  ): Result {
    return when {
      query.equals(EASTER_EGG_QUERY, ignoreCase = true) -> {
        Result.EasterEgg
      }

      query == AppListCommands.COMMAND_DEBUG_MODE -> {
        developerSettingsRepository.debugMode = true
        Result.DebugModeEnabled
      }

      query == AppListCommands.COMMAND_USER_MODE -> {
        developerSettingsRepository.debugMode = false
        Result.UserModeEnabled
      }

      query == AppListCommands.COMMAND_DUMP_APPS_INFO_TXT -> dump(ExportAppListUseCase.Format.PlainText, timestampMillis)

      query == AppListCommands.COMMAND_DUMP_APPS_INFO_MD -> dump(ExportAppListUseCase.Format.Markdown, timestampMillis)

      else -> {
        Result.None
      }
    }
  }

  private fun dump(format: ExportAppListUseCase.Format, timestampMillis: Long): Result.DumpAppsInfo {
    return Result.DumpAppsInfo(format, format.fileName(formatAppListTime(timestampMillis)))
  }

  sealed interface Result {
    data object None : Result
    data object EasterEgg : Result
    data object DebugModeEnabled : Result
    data object UserModeEnabled : Result

    data class DumpAppsInfo(
      val format: ExportAppListUseCase.Format,
      val fileName: String
    ) : Result
  }

  private companion object {
    private const val EASTER_EGG_QUERY = "Easter Egg"
  }
}
