package com.absinthe.libchecker.utils

import okio.Buffer
import okio.Sink
import okio.Source

/** Leaves both streams open. Probe one extra byte at the limit without writing it. */
internal inline fun Source.copyToLimited(sink: Sink, limit: Long, onProgress: () -> Unit = {}, onOverflow: () -> Nothing): Long {
  require(limit >= 0)
  val buffer = Buffer()
  var copied = 0L
  while (copied < limit) {
    val count = read(buffer, minOf(8192L, limit - copied))
    if (count == -1L) return copied
    sink.write(buffer, count)
    copied += count
    onProgress()
  }
  if (read(buffer, 1) != -1L) onOverflow()
  return copied
}
