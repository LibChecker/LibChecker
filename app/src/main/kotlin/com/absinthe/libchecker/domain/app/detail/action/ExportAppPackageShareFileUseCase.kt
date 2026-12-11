package com.absinthe.libchecker.domain.app.detail.action

import android.content.ContentResolver
import android.net.Uri
import com.absinthe.libchecker.utils.copyToDocument
import com.absinthe.libchecker.utils.withDocumentExportIo
import java.io.File

class ExportAppPackageShareFileUseCase(
  private val contentResolver: ContentResolver
) {

  suspend operator fun invoke(
    shareFile: File,
    destinationUri: Uri
  ) = withDocumentExportIo<Unit> {
    shareFile.inputStream().use { input ->
      input.copyToDocument {
        requireNotNull(contentResolver.openOutputStream(destinationUri, "wt")) { "Unable to open APK export destination" }
      }
    }
  }
}
