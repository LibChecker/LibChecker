package com.absinthe.libchecker.domain.snapshot.comparison.usecase

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.snapshot.comparison.archive.toArchiveSnapshot
import com.absinthe.libchecker.domain.snapshot.model.SnapshotDiffItem
import com.absinthe.libchecker.domain.snapshot.toPackageSnapshot
import com.absinthe.libchecker.utils.extensions.getAppName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class BuildPackageComparisonSnapshotItemUseCase(
  private val packageManager: PackageManager
) {

  suspend operator fun invoke(
    basePackage: PackageInfo,
    analysisPackage: PackageInfo
  ): SnapshotDiffItem = invoke(basePackage, AnalysisSource.Archive(analysisPackage))

  internal suspend operator fun invoke(
    basePackage: PackageInfo,
    archive: AnalysisSource.Archive
  ): SnapshotDiffItem = withContext(Dispatchers.IO) {
    val base = basePackage.toPackageSnapshot(0, basePackage.getAppName(packageManager).toString())
    val check = coroutineContext::ensureActive
    val analysis = archive.toArchiveSnapshot(0, packageManager, archive.resolveApks(check), check)
    val diff = snapshotPairDiff(base, analysis, base.packageName, base.lastUpdatedTime)
    if (archive.info.applicationInfo != null) {
      diff
    } else {
      // Detail displays an absent SDK value when the incoming package lacks application metadata.
      diff.copy(
        targetApiDiff = SnapshotDiffItem.DiffNode(base.targetApi),
        minSdkDiff = SnapshotDiffItem.DiffNode(base.minSdk)
      )
    }
  }
}
