package com.absinthe.libchecker.domain.app.list.export

import android.net.Uri
import com.absinthe.libchecker.utils.copyToDocument
import com.absinthe.libchecker.utils.withDocumentExportIo
import java.io.File
import java.io.OutputStream

fun interface ExportDocumentStore {
  fun open(uri: Uri): OutputStream
}

internal class NoAppsToExport : Exception()

internal suspend fun <T : Any> writeStagedDocument(
  cacheDirectory: () -> File,
  open: () -> OutputStream,
  beforeCommit: suspend () -> Unit = {},
  write: suspend (OutputStream) -> T
): T = withDocumentExportIo {
  val archive = File.createTempFile("lcapps-", ".tmp", cacheDirectory())
  try {
    val result = archive.outputStream().use { write(it) }
    archive.inputStream().use { input ->
      beforeCommit()
      input.copyToDocument(open)
    }
    result
  } finally {
    archive.delete()
  }
}
