package com.absinthe.libchecker.domain.app.list.export

interface InstalledAppsExport {
  suspend fun exportDocument(
    destination: String,
    beforeCommit: suspend () -> Unit,
    progress: suspend (Int) -> Unit
  ): ExportResult
}

data class ExportResult(val appCount: Int, val partialCount: Int)

internal class NoAppsToExport : Exception()
