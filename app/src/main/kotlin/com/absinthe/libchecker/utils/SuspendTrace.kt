package com.absinthe.libchecker.utils

import android.os.Trace
import java.util.concurrent.atomic.AtomicInteger

private val nextCookie = AtomicInteger()

// Keep platform calls outside the inlined coroutine body.
internal fun beginTrace(name: String): Int? {
  if (!OsUtils.atLeastQ() || !Trace.isEnabled()) return null
  val cookie = nextCookie.incrementAndGet()
  Trace.beginAsyncSection(name, cookie)
  return cookie
}

internal fun endTrace(name: String, cookie: Int) {
  if (OsUtils.atLeastQ()) Trace.endAsyncSection(name, cookie)
}

// A coroutine may resume on another worker. Thread-local trace sections cannot span suspension.
internal suspend inline fun <T> traceSuspendSection(name: String, crossinline block: suspend () -> T): T {
  val cookie = beginTrace(name) ?: return block()
  return try {
    block()
  } finally {
    endTrace(name, cookie)
  }
}
