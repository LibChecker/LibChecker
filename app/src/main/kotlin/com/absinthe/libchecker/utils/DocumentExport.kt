package com.absinthe.libchecker.utils

import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** The caller owns the prepared input. Opening a picked document may truncate existing content. */
internal suspend fun InputStream.copyToDocument(open: () -> OutputStream?): Boolean {
  currentCoroutineContext().ensureActive()
  val destination = open() ?: return false
  destination.use { copyTo(it) }
  return true
}

/** Return the completed export even if cancellation races the dispatch back from IO. */
internal suspend fun <T : Any> withDocumentExportIo(export: suspend () -> T): T {
  var completed: T? = null
  return try {
    withContext(Dispatchers.IO) { export().also { completed = it } }
  } catch (cancelled: CancellationException) {
    completed ?: throw cancelled
  }
}
