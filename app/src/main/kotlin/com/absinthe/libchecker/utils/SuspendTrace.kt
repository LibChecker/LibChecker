package com.absinthe.libchecker.utils

import android.os.Build
import android.os.Trace
import java.util.concurrent.atomic.AtomicInteger

private val nextCookie = AtomicInteger()

// A coroutine may resume on another worker. Thread-local trace sections cannot span suspension.
internal suspend inline fun <T> traceSuspendSection(name: String, crossinline block: suspend () -> T): T {
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || !Trace.isEnabled()) return block()
  val cookie = nextCookie.incrementAndGet()
  Trace.beginAsyncSection(name, cookie)
  return try {
    block()
  } finally {
    Trace.endAsyncSection(name, cookie)
  }
}
