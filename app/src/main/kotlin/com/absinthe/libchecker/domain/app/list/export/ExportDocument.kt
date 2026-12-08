package com.absinthe.libchecker.domain.app.list.export

import android.net.Uri
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

interface ExportDocumentStore {
  fun open(uri: Uri): OutputStream
  fun delete(uri: Uri): Boolean
}

internal class ResidualDocument(cause: Throwable) : Exception("Unable to delete incomplete document", cause)
internal class NoAppsToExport : Exception()

// Only for a fresh CreateDocument result. Closing the provider stream commits the file.
internal suspend fun <T : Any> writeCreatedDocument(
  open: () -> OutputStream,
  delete: () -> Boolean,
  write: suspend (OutputStream) -> T
): T {
  var committed: T? = null
  try {
    return withContext(Dispatchers.IO) {
      open().use { stream ->
        val result = write(stream)
        currentCoroutineContext().ensureActive()
        result
      }.also { committed = it }
    }
  } catch (failure: Throwable) {
    // Cancellation can race the dispatch back to the caller after a successful close.
    committed?.let { return it }
    withContext(NonCancellable + Dispatchers.IO) {
      try {
        check(delete())
      } catch (cleanup: Exception) {
        failure.addSuppressed(ResidualDocument(cleanup))
      }
    }
    throw failure
  }
}
