package com.absinthe.libchecker.domain.app.detail.presentation

import android.content.pm.ComponentInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.domain.app.AnalysisSource
import com.absinthe.libchecker.domain.app.detail.header.ArchiveHeaderIdentity
import com.absinthe.libchecker.domain.app.packageinfo.ArchiveComponentFlags
import com.absinthe.libchecker.utils.apk.ApkPreviewInfo

class DetailPackageState internal constructor(
  target: DetailAnalysisTarget?,
  val archiveDisplayName: String? = null
) {
  val isApk = target is DetailAnalysisTarget.Archive
  val isApkPreview = target is DetailAnalysisTarget.Preview
  var unresolvedComponentFlags: Map<ComponentInfo, ArchiveComponentFlags> = emptyMap()
  var archiveIdentity: ArchiveHeaderIdentity? = null
  var apkPreviewInfo: ApkPreviewInfo? = null
  lateinit var packageInfo: PackageInfo
    internal set

  fun hasPackageInfo() = ::packageInfo.isInitialized

  internal var source: AnalysisSource? = null

  fun analysisSource(): AnalysisSource {
    source?.takeIf { it.info === packageInfo }?.let { return it }
    return when {
      isApkPreview -> AnalysisSource.Preview(packageInfo)
      isApk -> AnalysisSource.Archive(packageInfo)
      else -> AnalysisSource.Installed(packageInfo)
    }.also { source = it }
  }

  fun packageName(): String = apkPreviewInfo?.packageName ?: packageInfo.packageName
}
