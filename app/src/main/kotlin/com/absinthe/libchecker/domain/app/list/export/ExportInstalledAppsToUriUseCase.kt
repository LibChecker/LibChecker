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
) : InstalledAppsExport {

  override suspend fun exportDocument(
    destination: String,
    beforeCommit: suspend () -> Unit,
    progress: suspend (Int) -> Unit
  ): ExportResult {
    val result = writeStagedDocument(
      cacheDirectory = { context.cacheDir },
      open = { documents.open(Uri.parse(destination)) },
      beforeCommit = beforeCommit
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
