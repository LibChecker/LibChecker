package com.absinthe.libchecker.domain.snapshot.detail.usecase

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class CreateSnapshotReportShareUriUseCase(private val context: Context) {
  suspend operator fun invoke(report: String): Result<Uri> = withContext(Dispatchers.IO) {
    runCatching {
      val reportDir = createReportDirectoryForTest(context.cacheDir).apply {
        check(exists() || mkdirs()) { "Failed to create snapshot report cache directory" }
      }
      val reportFile = createReportFileForTest(reportDir, Clock.System.now().toEpochMilliseconds())
      reportFile.writeText(report, Charsets.UTF_8)
      FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        reportFile
      )
    }
  }

  internal companion object {
    const val SNAPSHOT_REPORT_CACHE_DIRECTORY = "shared_snapshot_reports"
    const val SNAPSHOT_REPORT_FILE_PREFIX = "LibChecker-snapshot-report-"

    fun createReportDirectoryForTest(cacheDir: File): File = File(cacheDir, SNAPSHOT_REPORT_CACHE_DIRECTORY)

    fun createReportFileForTest(reportDir: File, timestamp: Long): File = File(reportDir, "$SNAPSHOT_REPORT_FILE_PREFIX$timestamp.txt")
  }
}
