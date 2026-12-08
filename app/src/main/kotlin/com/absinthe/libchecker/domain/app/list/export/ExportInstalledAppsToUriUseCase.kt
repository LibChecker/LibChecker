package com.absinthe.libchecker.domain.app.list.export

import android.content.Context
import android.net.Uri
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository

class ExportInstalledAppsToUriUseCase(
  private val context: Context,
  private val documents: ExportDocumentStore,
  private val icons: ExportIconSource,
  private val packageSource: ExportPackageSource,
  private val installedAppRepository: InstalledAppRepository,
  private val buildAppExportNativeLibraries: BuildAppExportNativeLibrariesUseCase
) {

  suspend fun exportCreatedDocument(
    uri: Uri,
    progress: suspend (Int) -> Unit
  ): LcAppsExporter.ExportResult {
    val result = writeCreatedDocument(
      open = { documents.open(uri) },
      delete = { documents.delete(uri) }
    ) { stream ->
      LcAppsExporter.export(
        context = context,
        icons = icons,
        packageSource = packageSource,
        installedAppRepository = installedAppRepository,
        buildAppExportNativeLibraries = buildAppExportNativeLibraries,
        outputStream = stream,
        progress = progress
      )
    }
    progress(100)
    return result
  }
}
