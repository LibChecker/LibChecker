package com.absinthe.libchecker.domain.app.detail.packageinfo

import android.content.pm.PackageInfo
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.apk.ApkPreviewInfo
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class GetAppDetailPackageSizeUseCase {

  suspend operator fun invoke(
    packageInfo: PackageInfo,
    apkPreviewInfo: ApkPreviewInfo?,
    isApkPreview: Boolean,
    isApk: Boolean = false
  ): AppDetailPackageSize = withContext(Dispatchers.IO) {
    val basePath = packageInfo.applicationInfo?.sourceDir
    val baseFile = basePath?.takeIf { it.isNotEmpty() }?.let(::File)
    val files = buildList {
      add(
        AppDetailPackageFile(
          name = baseFile?.name?.takeIf { it.isNotEmpty() } ?: "base.apk",
          size = apkPreviewInfo?.packageSize ?: baseFile?.length() ?: 0L,
          isBase = true,
          sourceFile = if (isApkPreview) null else baseFile?.readableApk()
        )
      )
      if (!isApkPreview) {
        val paths = if (isApk || basePath.isNullOrEmpty()) {
          packageInfo.applicationInfo?.splitSourceDirs
        } else {
          PackageUtils.getSplitsSourceDir(packageInfo)
        }
        paths.orEmpty().distinct()
          .filter { it.isNotEmpty() && it != basePath }
          .forEach { path ->
            val file = File(path)
            add(AppDetailPackageFile(file.name, file.length(), sourceFile = file.readableApk()))
          }
      }
    }.sortedWith(compareByDescending<AppDetailPackageFile> { it.size }.thenByDescending { it.isBase }.thenBy { it.name })
    AppDetailPackageSize(files)
  }

  private fun File.readableApk(): File? = takeIf { isAbsolute && extension.equals("apk", ignoreCase = true) && isFile && canRead() }
}

data class AppDetailPackageFile(
  val name: String,
  val size: Long,
  val isBase: Boolean = false,
  val sourceFile: File? = null
)

data class AppDetailPackageSize(val files: List<AppDetailPackageFile>) {
  val totalSize: Long = files.sumOf { it.size }
  val hasSplits: Boolean get() = files.size > 1

  fun fractionOfTotal(file: AppDetailPackageFile): Double = if (totalSize > 0) file.size.toDouble() / totalSize else 0.0
}
