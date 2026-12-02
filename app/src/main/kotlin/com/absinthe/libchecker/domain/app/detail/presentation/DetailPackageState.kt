package com.absinthe.libchecker.domain.app.detail.presentation

import android.content.pm.ComponentInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.domain.app.detail.header.ArchiveHeaderIdentity
import com.absinthe.libchecker.domain.app.packageinfo.ArchiveComponentFlags
import com.absinthe.libchecker.utils.apk.ApkPreviewInfo
import kotlinx.coroutines.flow.MutableStateFlow

class DetailPackageState {
  var isApk = false
    private set
  var isApkPreview = false
    private set
  var archiveDisplayName: String? = null
    private set
  var unresolvedComponentFlags: Map<ComponentInfo, ArchiveComponentFlags> = emptyMap()
  var archiveIdentity: ArchiveHeaderIdentity? = null

  lateinit var packageInfo: PackageInfo
    private set

  var apkPreviewInfo: ApkPreviewInfo? = null
  val packageInfoStateFlow = MutableStateFlow<PackageInfo?>(null)

  fun setPackageInfo(packageInfo: PackageInfo) {
    this.packageInfo = packageInfo
    packageInfoStateFlow.value = packageInfo
  }

  fun startInstalledMode() {
    isApk = false
    isApkPreview = false
    apkPreviewInfo = null
    archiveDisplayName = null
    unresolvedComponentFlags = emptyMap()
    archiveIdentity = null
  }

  fun startApkMode(displayName: String? = null) {
    startInstalledMode()
    isApk = true
    archiveDisplayName = displayName
  }

  fun startApkPreviewMode() {
    startInstalledMode()
    isApkPreview = true
  }

  fun hasPackageInfo(): Boolean {
    return packageInfoStateFlow.value != null
  }

  fun packageName(): String {
    return apkPreviewInfo?.packageName ?: packageInfo.packageName
  }
}
