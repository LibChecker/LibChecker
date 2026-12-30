package com.absinthe.libchecker

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Timer
import java.util.TimerTask
import kotlin.concurrent.schedule
import org.junit.runner.Description
import org.junit.runner.Result
import org.junit.runner.notification.RunListener

// debuggerd -j requires root on managed images. Keep the timer off both the UI
// and instrumentation threads. The host owns the deadline if the VM itself hangs.
class SlowTestListener : RunListener() {
  private val timer = Timer("SlowTestListener", true)
  private var pending: TimerTask? = null

  override fun testRunStarted(description: Description) {
    Log.i("LCWatchdog", "tests=${description.testCount()}")
  }

  override fun testStarted(description: Description) {
    val delay = InstrumentationRegistry.getArguments().getString("stackDumpAfterMs")?.toLong() ?: 75_000L
    pending = timer.schedule(delay) {
      Log.w("LCWatchdog", "Slow test: ${description.displayName}")
      Thread.getAllStackTraces().forEach { (thread, trace) ->
        Log.w("LCWatchdog", "${thread.name} ${thread.state}\n${trace.joinToString("\n")}")
      }
    }
  }

  override fun testFinished(description: Description) {
    pending?.cancel()
    timer.purge()
  }

  override fun testRunFinished(result: Result) {
    timer.cancel()
  }
}
