package com.absinthe.libchecker.domain.app.detail.action

import android.content.Context
import android.content.pm.PackageInfo
import androidx.core.content.FileProvider
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.extensions.getAppName
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.isSplitsApk
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext

class PrepareAppPackageShareFileUseCase(
  private val context: Context,
  private val applicationId: String,
  private val installedAppRepository: InstalledAppRepository
) {

  private val packageManager = context.packageManager
  private val illegalFilenameChars = Regex("""[\\/:*?"<>|]""")

  suspend operator fun invoke(
    cacheDir: File,
    packageName: String
  ): AppPackageShareFile = withContext(Dispatchers.IO) {
    val packageInfo = installedAppRepository.getPackageInfo(packageName)
      ?: error("PackageInfo not found for $packageName")
    val applicationInfo = packageInfo.applicationInfo
      ?: error("No ApplicationInfo")
    val sourceDir = applicationInfo.sourceDir
      ?: error("No sourceDir")
    val sourceFile = File(sourceDir)
    val splitFiles = PackageUtils.getSplitsSourceDir(packageInfo)
      ?.map { path -> File(path) }
      ?: emptyList()
    val hasSplits = packageInfo.isSplitsApk() && splitFiles.isNotEmpty()
    val name = buildSuggestedPackageFileName(packageInfo, hasSplits)
    val operation = currentCoroutineContext()
    val targetFile = PackageShareCache.publish(cacheDir, name) { temporary ->
      if (hasSplits) {
        buildApksArchive(temporary, sourceFile, splitFiles, operation)
      } else {
        sourceFile.inputStream().use { input ->
          temporary.outputStream().use { output -> input.copyPackageTo(output, operation) }
        }
      }
    }

    AppPackageShareFile(
      file = targetFile,
      mimeType = inferMimeType(targetFile),
      contentUri = FileProvider.getUriForFile(
        context,
        "$applicationId.fileprovider",
        targetFile
      )
    )
  }

  private fun buildSuggestedPackageFileName(
    packageInfo: PackageInfo,
    hasSplits: Boolean
  ): String {
    val appName = packageInfo.getAppName(packageManager).takeUnless { it.isNullOrBlank() }
      ?: packageInfo.packageName
    val versionName = packageInfo.versionName.orEmpty()
    val versionCode = packageInfo.getVersionCode()
    val raw = "${appName}_${versionName}_$versionCode"
    val sanitized = raw.replace(illegalFilenameChars, "_")
    val extension = if (hasSplits) "apks" else "apk"
    return "$sanitized.$extension"
  }

  private fun buildApksArchive(targetFile: File, baseApk: File, splits: List<File>, operation: CoroutineContext) {
    ZipOutputStream(BufferedOutputStream(FileOutputStream(targetFile))).use { zos ->
      // APK files are already ZIP archives. Recompressing them wastes CPU for negligible savings.
      zos.setLevel(Deflater.NO_COMPRESSION)
      fun putFile(file: File) {
        val entry = ZipEntry(file.name)
        entry.time = file.lastModified()
        zos.putNextEntry(entry)
        file.inputStream().use { input ->
          input.copyPackageTo(zos, operation)
        }
        zos.closeEntry()
      }
      putFile(baseApk)
      splits.forEach { split ->
        putFile(split)
      }
    }
  }

  private fun inferMimeType(file: File): String {
    return if (file.extension.equals("apks", ignoreCase = true)) {
      "application/octet-stream"
    } else {
      MIMETYPE_APK
    }
  }

  private companion object {
    const val MIMETYPE_APK = "application/vnd.android.package-archive"
  }
}
