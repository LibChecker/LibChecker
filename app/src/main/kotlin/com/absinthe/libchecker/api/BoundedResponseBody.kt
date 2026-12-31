package com.absinthe.libchecker.api

import com.absinthe.libchecker.api.request.NetworkFailure
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.ResponseBody
import okio.Buffer

/** Closes the response and returns null if its declared or actual size exceeds the limit. */
internal fun ResponseBody.readBytesWithinLimit(maxBytes: Int, context: CoroutineContext): ByteArray? = use { body ->
  if (body.contentLength() > maxBytes) return@use null

  val buffer = Buffer()
  val source = body.source()
  val readLimit = maxBytes + 1L
  while (buffer.size < readLimit) {
    val count = source.read(buffer, readLimit - buffer.size)
    context.ensureActive()
    if (count == -1L) return@use buffer.readByteArray()
  }
  null
}

internal suspend fun <T> Call.consume(read: CoroutineContext.(ResponseBody) -> T): T = cancellable {
  execute().use { response ->
    if (!response.isSuccessful) throw NetworkFailure.Http(response.code)
    read(response.body)
  }
}

/** Keep cancellation attached while opening a response or consuming a blocked read. */
internal suspend fun <T> Call.cancellable(block: CoroutineContext.() -> T): T = withContext(Dispatchers.IO) {
  suspendCancellableCoroutine { continuation ->
    continuation.invokeOnCancellation { cancel() }
    continuation.resumeWith(runCatching { continuation.context.block() })
  }
}
