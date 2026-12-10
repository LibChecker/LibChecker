package com.absinthe.libchecker.domain.snapshot.detail.usecase

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SnapshotReportSharePathTest {

  @Test
  fun keepsSnapshotReportsInDedicatedCacheDirectory() {
    val cacheDir = File("/tmp/libchecker-test-cache")
    val reportDir = CreateSnapshotReportShareUriUseCase.createReportDirectoryForTest(cacheDir)

    assertEquals("shared_snapshot_reports", reportDir.name)
    assertEquals(cacheDir, reportDir.parentFile)
  }

  @Test
  fun usesTextReportFileName() {
    val reportFile = CreateSnapshotReportShareUriUseCase.createReportFileForTest(File("/tmp"), 1L)

    assertTrue(reportFile.name.startsWith("LibChecker-snapshot-report-"))
    assertEquals("txt", reportFile.extension)
  }
}
