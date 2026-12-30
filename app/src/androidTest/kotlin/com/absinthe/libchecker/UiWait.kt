package com.absinthe.libchecker

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

// An animated screen may never become idle. Bound the main-thread handoff too.
internal fun awaitUiState(message: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
  val main = Looper.getMainLooper()
  check(Looper.myLooper() != main)
  val handler = Handler(main)
  val start = SystemClock.elapsedRealtime()
  val deadline = start + timeoutMs
  var last = "no main-thread response"
  while (SystemClock.elapsedRealtime() < deadline) {
    val probe = FutureTask {
      if (condition()) {
        null
      } else {
        ActivityLifecycleMonitorRegistry.getInstance()
          .getActivitiesInStage(Stage.RESUMED).map { it.javaClass.simpleName }
      }
    }
    check(handler.post(probe))
    try {
      val resumed = probe.get(deadline - SystemClock.elapsedRealtime(), TimeUnit.MILLISECONDS) ?: return
      last = "resumed=$resumed"
    } catch (error: ExecutionException) {
      throw error.cause ?: error
    } catch (_: TimeoutException) {
      last += ", main thread blocked at ${main.thread.stackTrace.take(8)}"
      break
    } finally {
      probe.cancel(false)
      handler.removeCallbacks(probe)
    }
    Thread.sleep(20)
  }
  throw AssertionError("$message after ${SystemClock.elapsedRealtime() - start}ms ($last)")
}

internal inline fun <reified T : Activity> ActivityScenario<T>.awaitActivity(
  message: String,
  timeoutMs: Long = 10_000,
  crossinline condition: (T) -> Boolean
) {
  awaitUiState(message, timeoutMs) {
    // Recreation leaves a gap in which onActivity would throw. Probe on the
    // same main-loop turn as the lifecycle check.
    if (ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).none { it is T }) {
      return@awaitUiState false
    }
    var ready = false
    onActivity { ready = condition(it) }
    ready
  }
}
