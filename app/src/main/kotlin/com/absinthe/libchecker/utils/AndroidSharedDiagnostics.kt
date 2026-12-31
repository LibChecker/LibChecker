package com.absinthe.libchecker.utils

import android.os.Trace
import com.absinthe.libchecker.diagnostics.SharedDiagnostics
import timber.log.Timber

internal object AndroidSharedDiagnostics : SharedDiagnostics {
  override fun begin(name: String) = Trace.beginSection(name)
  override fun end() = Trace.endSection()
  override fun beginAsync(name: String) = beginTrace(name)
  override fun endAsync(name: String, cookie: Int) = endTrace(name, cookie)
  override fun warn(error: Throwable, message: String?) = Timber.w(error, message)
  override fun error(error: Throwable, message: String?) = Timber.e(error, message)
  override fun debug(message: String, value: Any?) = Timber.d(message, value)
}
