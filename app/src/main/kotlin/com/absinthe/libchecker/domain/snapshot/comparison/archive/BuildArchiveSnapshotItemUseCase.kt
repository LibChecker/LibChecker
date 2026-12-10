package com.absinthe.libchecker.domain.snapshot.comparison.archive

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.annotation.PROVIDER
import com.absinthe.libchecker.annotation.RECEIVER
import com.absinthe.libchecker.annotation.SERVICE
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.app.packageinfo.PrepareApkAnalysisPackageUseCase
import com.absinthe.libchecker.domain.app.packageinfo.PrepareApkAnalysisPackageUseCase.Result
import com.absinthe.libchecker.domain.app.packageinfo.deleteApkAnalysisCache
import com.absinthe.libchecker.domain.snapshot.toPackageSnapshot
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.dex.DexStatsCollector
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.getCompileSdkVersion
import com.absinthe.libchecker.utils.extensions.getPackageSize
import com.absinthe.libchecker.utils.extensions.getPermissionsList
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.isArchivedPackage
import com.absinthe.libchecker.utils.toJson
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.zhanghai.android.appiconloader.AppIconLoader

class BuildArchiveSnapshotItemUseCase(
  private val context: Context,
  private val prepare: PrepareApkAnalysisPackageUseCase
) {

  suspend operator fun invoke(
    uri: Uri,
    cacheDir: File,
    iconSize: Int,
    onNotEnoughStorageSpace: () -> Unit
  ): ArchiveSnapshotItem? = withContext(Dispatchers.IO) {
    val result = prepare(cacheDir, uri)
    try {
      when (result) {
        is Result.Available -> {
          val info = result.packageInfo
          val app = info.applicationInfo ?: return@withContext null
          ArchiveSnapshotItem(
            snapshotItem = info.toPackageSnapshot(-1L, context.packageManager.getApplicationLabel(app).toString()),
            icon = AppIconLoader(iconSize, false, context).loadIcon(app)
          )
        }

        Result.NotEnoughStorage -> {
          onNotEnoughStorageSpace()
          null
        }

        is Result.InvalidPackage, Result.Unreadable -> null
      }
    } finally {
      // The comparison keeps only materialized values. No reader needs the import after this point.
      result.file?.deleteApkAnalysisCache()
    }
  }
}

data class ArchiveSnapshotItem(
  val snapshotItem: SnapshotItem,
  val icon: Bitmap
)
