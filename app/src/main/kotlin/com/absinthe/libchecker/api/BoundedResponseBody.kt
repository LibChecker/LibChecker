package com.absinthe.libchecker.api

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.ResponseBody
import okio.Buffer

/** Closes the response and returns null if its declared or actual size exceeds the limit. */
internal suspend fun ResponseBody.readBytesWithinLimit(maxBytes: Int): ByteArray? = use { body ->
  coroutineContext.ensureActive()
  if (body.contentLength() > maxBytes) return@use null

  val buffer = Buffer()
  val source = body.source()
  val readLimit = maxBytes + 1L
  while (buffer.size < readLimit) {
    val count = source.read(buffer, readLimit - buffer.size)
    coroutineContext.ensureActive()
    if (count == -1L) return@use buffer.readByteArray()
  }
  null
}
