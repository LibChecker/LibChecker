package com.absinthe.libchecker.domain.app.detail.action

import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageInfo
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import com.absinthe.libchecker.compat.ZipFileCompat
import com.absinthe.libchecker.domain.app.detail.model.LibStringItem
import com.absinthe.libchecker.utils.OsUtils
import java.io.File
import java.io.InputStream
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import timber.log.Timber

class ExtractNativeLibraryUseCase(
  private val context: Context,
  private val applicationId: String
) {

  suspend operator fun invoke(
    packageInfo: PackageInfo,
    item: LibStringItem,
    isApkPreview: Boolean
  ): Result<Unit> = withContext(Dispatchers.IO) {
    Timber.d("Extract ELF: $item")

    val operation = currentCoroutineContext()
    runCatching {
      if (isApkPreview) {
        error("not available in apk preview mode")
      }
      val elfSourcePath = item.source ?: error("elf source is null")
      val sourceFile = getSourceFile(packageInfo, item.process)

      ZipFileCompat(sourceFile).use { zipFile ->
        val entry = zipFile.getEntry(elfSourcePath) ?: error("Failed to find elf entry")
        zipFile.getInputStream(entry).use { inputStream ->
          writeElf(
            packageName = packageInfo.packageName,
            elfSourcePath = elfSourcePath,
            elfFileName = item.name,
            inputStream = inputStream,
            operation = operation
          )
        }
      }
    }.onFailure { if (it is CancellationException) throw it }
  }

  private fun getSourceFile(packageInfo: PackageInfo, sourceApkName: String?): File {
    val sourceDir = packageInfo.applicationInfo?.sourceDir ?: error("apk source file is invalid")
    val sourceFile = File(sourceDir).parentFile
      ?.resolve(sourceApkName ?: error("apk source file is invalid"))
      ?: error("apk source file is invalid")

    if (!sourceFile.exists() || !sourceFile.canRead()) {
      error("apk source file is invalid")
    }
    return sourceFile
  }

  private fun writeElf(
    packageName: String,
    elfSourcePath: String,
    elfFileName: String,
    inputStream: InputStream,
    operation: CoroutineContext
  ) {
    require(File(elfFileName).name == elfFileName && elfFileName.isNotBlank())
    val dir = buildTargetDir(packageName, elfSourcePath)
    require(dir.split(File.separatorChar).none { it == ".." })

    if (OsUtils.atLeastQ()) {
      writeElfWithMediaStore(dir, elfFileName, inputStream, operation)
    } else {
      writeElfToDownloads(dir, elfFileName, inputStream, operation = operation)
    }
  }

  private fun buildTargetDir(packageName: String, elfSourcePath: String): String {
    val sourceParent = elfSourcePath.substringBeforeLast(File.separator, missingDelimiterValue = "")
    return listOf(applicationId, packageName, sourceParent)
      .filter(String::isNotBlank)
      .joinToString(File.separator)
  }

  @RequiresApi(Build.VERSION_CODES.Q)
  private fun writeElfWithMediaStore(
    dir: String,
    elfFileName: String,
    inputStream: InputStream,
    operation: CoroutineContext
  ) {
    val contentValues = ContentValues().apply {
      put(MediaStore.MediaColumns.IS_PENDING, 1)
      put(MediaStore.MediaColumns.DISPLAY_NAME, elfFileName)
      put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
      put(
        MediaStore.MediaColumns.RELATIVE_PATH,
        Environment.DIRECTORY_DOWNLOADS + File.separator + dir
      )
    }

    val uri = context.contentResolver.insert(
      MediaStore.Downloads.EXTERNAL_CONTENT_URI,
      contentValues
    ) ?: error("Failed to create MediaStore entry")

    runCatching {
      context.contentResolver.openOutputStream(uri)?.use { outputStream ->
        inputStream.copyPackageTo(outputStream, operation)
      } ?: error("Failed to open output stream")
      val published = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
      check(context.contentResolver.update(uri, published, null, null) == 1) { "Failed to publish MediaStore entry" }
    }.getOrElse { error ->
      runCatching { context.contentResolver.delete(uri, null, null) }.exceptionOrNull()?.let(error::addSuppressed)
      throw error
    }
  }

  internal fun writeElfToDownloads(
    dir: String,
    elfFileName: String,
    inputStream: InputStream,
    downloadsDir: File = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
    operation: CoroutineContext = EmptyCoroutineContext
  ): File {
    val parentDir = downloadsDir.resolve(dir).takeIf { it.exists() || it.mkdirs() }
      ?: (context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: File(context.filesDir, Environment.DIRECTORY_DOWNLOADS))
        .resolve(dir)
        .apply {
          if (!exists() && !mkdirs()) {
            error("Failed to create $absolutePath")
          }
        }

    val targetFile = parentDir.resolve(elfFileName)
    val temporary = File.createTempFile("elf-", ".partial", parentDir)
    try {
      temporary.outputStream().use { outputStream -> inputStream.copyPackageTo(outputStream, operation) }
      check(temporary.renameTo(targetFile)) { "Failed to publish extracted library" }
      return targetFile
    } finally {
      temporary.delete()
    }
  }
}
