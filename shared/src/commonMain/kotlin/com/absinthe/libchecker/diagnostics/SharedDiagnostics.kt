package com.absinthe.libchecker.diagnostics

import kotlin.concurrent.Volatile

/** Installed once by the host. Standalone consumers need no tracing or logging backend. */
interface SharedDiagnostics {
  fun begin(name: String)
  fun end()
  fun beginAsync(name: String): Int?
  fun endAsync(name: String, cookie: Int)
  fun warn(error: Throwable, message: String? = null)
  fun error(error: Throwable, message: String? = null)
  fun debug(message: String, value: Any?)

  companion object {
    @Volatile
    var sink: SharedDiagnostics? = null
  }
}

internal inline fun <T> traceSection(name: String, block: () -> T): T {
  val sink = SharedDiagnostics.sink ?: return block()
  sink.begin(name)
  return try {
    block()
  } finally {
    sink.end()
  }
}

internal suspend inline fun <T> traceSuspendSection(name: String, crossinline block: suspend () -> T): T {
  val sink = SharedDiagnostics.sink ?: return block()
  val cookie = sink.beginAsync(name) ?: return block()
  return try {
    block()
  } finally {
    sink.endAsync(name, cookie)
  }
}
