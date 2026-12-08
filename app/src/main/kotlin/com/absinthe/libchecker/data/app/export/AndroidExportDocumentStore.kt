package com.absinthe.libchecker.data.app.export

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import com.absinthe.libchecker.domain.app.list.export.ExportDocumentStore

internal class AndroidExportDocumentStore(private val resolver: ContentResolver) : ExportDocumentStore {
  override fun open(uri: Uri) = checkNotNull(resolver.openOutputStream(uri)) { "Unable to open output stream" }
  override fun delete(uri: Uri) = DocumentsContract.deleteDocument(resolver, uri)
}
