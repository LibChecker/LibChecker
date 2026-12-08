package com.absinthe.libchecker.domain.app.list.export

import android.net.Uri
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

fun interface ExportDocumentStore {
  fun open(uri: Uri): OutputStream
}

internal class NoAppsToExport : Exception()

internal suspend fun <T : Any> writeStagedDocument(
  cacheDirectory: () -> File,
  open: () -> OutputStream,
  beforeCommit: suspend () -> Unit = {},
  write: suspend (OutputStream) -> T
): T {
  var committed: T? = null
  runCatching {
    return withContext(Dispatchers.IO) {
      val archive = File.createTempFile("lcapps-", ".tmp", cacheDirectory())
      try {
        val result = archive.outputStream().use { write(it) }
        archive.inputStream().use { input ->
          beforeCommit()
          currentCoroutineContext().ensureActive()
          // CreateDocument can return an existing file. Once truncated, finish the copy
          // even if cancellation arrives. Only the private staging file belongs to us.
          open().use { output -> input.copyTo(output) }
          committed = result
        }
        result
      } finally {
        archive.delete()
      }
    }
  }.getOrElse { cancelled ->
    if (cancelled !is CancellationException) throw cancelled
    // Cancellation can race dispatch back to the caller after a successful close.
    return committed ?: throw cancelled
  }
}
