package com.absinthe.libchecker.domain.app.list.export

import android.os.SystemClock
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class ExportStage {
  ICONS,
  ICON_ENCODE,
  ICON_WRITE,
  LOAD_PACKAGE_INFO,
  NATIVE_LIBS,
  INTENT_ACTIONS,
  COMPONENTS,
  BUILD_FEATURES,
  SIGNATURES,
  ANALYSIS_PROFILE,
  WRITE_JSON
}

internal class ExportProfiler(
  private val appCount: Int
) {
  private val totals = LongArray(ExportStage.entries.size)

  suspend fun <T> measure(
    stage: ExportStage,
    packageProfile: PackageExportProfile? = null,
    block: suspend () -> T
  ): T {
    currentCoroutineContext().ensureActive()
    val startedAt = SystemClock.elapsedRealtime()
    return try {
      block()
    } finally {
      val duration = SystemClock.elapsedRealtime() - startedAt
      synchronized(totals) {
        totals[stage.ordinal] += duration
      }
      packageProfile?.add(stage, duration)
    }
  }

  fun summary(): String {
    val snapshot = synchronized(totals) {
      totals.copyOf()
    }
    return ExportStage.entries.joinToString(prefix = "stages=[", postfix = "]") { stage ->
      "${stage.name.lowercase(Locale.US)}=${snapshot[stage.ordinal]}ms"
    } + " avgPerApp=${if (appCount > 0) snapshot.sum() / appCount else 0}ms"
  }
}

internal class PackageExportProfile(
  private val packageName: String
) {
  private val totals = LongArray(ExportStage.entries.size)

  fun add(stage: ExportStage, duration: Long) {
    totals[stage.ordinal] += duration
  }

  fun summary(): String {
    return ExportStage.entries
      .filter { totals[it.ordinal] > 0 }
      .joinToString(prefix = "stages=[", postfix = "]") { stage ->
        "${stage.name.lowercase(Locale.US)}=${totals[stage.ordinal]}ms"
      } + " package=$packageName"
  }
}
