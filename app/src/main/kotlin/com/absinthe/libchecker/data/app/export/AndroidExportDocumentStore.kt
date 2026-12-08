package com.absinthe.libchecker.data.app.export

import android.content.ContentResolver
import android.net.Uri
import com.absinthe.libchecker.domain.app.list.export.ExportDocumentStore

internal class AndroidExportDocumentStore(private val resolver: ContentResolver) : ExportDocumentStore {
  override fun open(uri: Uri) = checkNotNull(resolver.openOutputStream(uri, "wt")) { "Unable to open output stream" }
}
