package com.absinthe.libchecker.utils

import android.os.Trace

internal inline fun <T> traceSection(sectionName: String, block: () -> T): T {
  Trace.beginSection(sectionName)
  return try {
    block()
  } finally {
    Trace.endSection()
  }
}
