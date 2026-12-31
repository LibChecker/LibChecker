package com.absinthe.libchecker.domain.snapshot.comparison.archive

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.ResolvedApks
import com.absinthe.libchecker.domain.app.packageinfo.PrepareApkAnalysisPackageUseCase
import com.absinthe.libchecker.domain.app.packageinfo.PrepareApkAnalysisPackageUseCase.Result
import com.absinthe.libchecker.domain.app.packageinfo.deleteApkAnalysisCache
import com.absinthe.libchecker.domain.snapshot.comparison.model.ArchivePreparation
import com.absinthe.libchecker.domain.snapshot.comparison.model.PreparedSnapshotArchive
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonInput
import com.absinthe.libchecker.domain.snapshot.comparison.model.SnapshotComparisonInputs
import com.absinthe.libchecker.domain.snapshot.readSnapshotFields
import com.absinthe.libchecker.domain.snapshot.toPackageSnapshot
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.dex.DexStatsCollector
import com.absinthe.libchecker.utils.extensions.getOrElseRecoverable
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import me.zhanghai.android.appiconloader.AppIconLoader

class BuildArchiveSnapshotItemUseCase(
  private val context: Context,
  private val prepare: PrepareApkAnalysisPackageUseCase
) {

  suspend fun prepareArchives(
    inputs: SnapshotComparisonInputs,
    iconSize: Int,
    resolveCacheDir: () -> File
  ): ArchivePreparation {
    val cacheDir = resolveCacheDir()
    var insufficientSpace = false
    suspend fun read(input: SnapshotComparisonInput): ArchiveSnapshotItem? {
      val document = input.document ?: return null
      return runCatching {
        invoke(Uri.parse(document.location), cacheDir, iconSize) { insufficientSpace = true }
      }.getOrElseRecoverable { null }
    }
    val left = read(inputs.left)
    val right = read(inputs.right)
    return ArchivePreparation(left, right, insufficientSpace)
  }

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
          val source = result.archive.source
          val check = coroutineContext::ensureActive
          val members = source.resolveApks(check)
          val app = source.info.applicationInfo?.let(members::forResources) ?: return@withContext null
          ArchiveSnapshotItem(
            snapshotItem = source.toArchiveSnapshot(-1L, context.packageManager, members, check),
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

// Both archive comparison entry points must use exactly the selected members,
// including their manifest names. Never rediscover files in the staging directory.
internal fun AnalysisSource.Archive.toArchiveSnapshot(
  timestamp: Long,
  packageManager: PackageManager,
  members: ResolvedApks,
  checkCancelled: () -> Unit
): SnapshotItem {
  val app = info.applicationInfo ?: return info.toPackageSnapshot(timestamp, "null")
  val selected = if (app.splitSourceDirs.isNullOrEmpty()) null else declarations.read(members, checkCancelled)
  val components = selected?.info ?: info
  val label = packageManager.getApplicationLabel(members.forResources(app)).toString()
  val fields = info.readSnapshotFields(
    components = components,
    activityNames = PackageUtils.getComponentStringList(components, ACTIVITY, false),
    archiveSplits = members.splits
  ) { _, entries ->
    DexStatsCollector.collect(app.sourceDir, members.splits.toTypedArray(), members.splitNames, entries)
  }
  checkCancelled()
  val row = info.toPackageSnapshot(timestamp, label, fields, members.files.sumOf(File::length))
  return if (members.selectionKnown && selected?.complete != false && members.revision.isCurrent()) {
    row
  } else {
    row.copy(dexStatsAvailable = false, resourceStatsAvailable = false)
  }
}

data class ArchiveSnapshotItem(
  override val snapshotItem: SnapshotItem,
  val icon: Bitmap
) : PreparedSnapshotArchive
