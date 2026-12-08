package com.absinthe.libchecker.macrobenchmark

import android.content.Intent
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.MemoryUsageMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test

class SnapshotBenchmark {
  @get:Rule
  val benchmarkRule = MacrobenchmarkRule()

  @Test
  @OptIn(ExperimentalMetricApi::class)
  fun captureInstalledApps() = benchmarkRule.measureRepeated(
    packageName = TARGET,
    metrics = listOf(MemoryUsageMetric(MemoryUsageMetric.Mode.Max)),
    compilationMode = CompilationMode.None(),
    iterations = 3,
    setupBlock = {
      requireUncontaminatedBenchmarkEnvironment()
      killProcess()
    }
  ) {
    startActivityAndWait(
      Intent().setClassName(TARGET, "com.absinthe.libchecker.SnapshotBenchmarkActivity")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    )
    val result = requireNotNull(device.wait(Until.findObject(By.pkg(TARGET).textStartsWith("snapshotMs=")), 300_000))
    reportSample("snapshotMs", result.text.substringAfter('=').toLong())
  }

  private companion object {
    const val TARGET = "com.absinthe.libchecker.debug"
  }
}
