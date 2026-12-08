package com.absinthe.libchecker.domain.app.detail.action

import android.content.ContentResolver
import android.net.Uri
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

class ExportAppPackageShareFileUseCase(
  private val contentResolver: ContentResolver
) {

  suspend operator fun invoke(
    shareFile: File,
    destinationUri: Uri
  ) = withContext(Dispatchers.IO) {
    val operation = currentCoroutineContext()
    shareFile.inputStream().use { input ->
      contentResolver.openOutputStream(destinationUri, "wt")?.use { output ->
        input.copyPackageTo(output, operation)
      } ?: error("OutputStream is null")
    }
  }
}
