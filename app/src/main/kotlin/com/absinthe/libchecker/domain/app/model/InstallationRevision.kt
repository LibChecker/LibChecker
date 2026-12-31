package com.absinthe.libchecker.domain.app.model

import android.content.pm.PackageInfo
import com.absinthe.libchecker.domain.app.list.model.AppListEntry
import com.absinthe.libchecker.utils.FreezeUtils
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.isArchivedPackage

internal fun PackageInfo.sameInstalledVersion(other: PackageInfo): Boolean = packageName == other.packageName && firstInstallTime == other.firstInstallTime &&
  lastUpdateTime == other.lastUpdateTime && getVersionCode() == other.getVersionCode() &&
  isArchivedPackage() == other.isArchivedPackage()

internal fun PackageInfo.sameInstalledVersion(row: AppListEntry): Boolean = packageName == row.packageName && firstInstallTime == row.installedTime &&
  lastUpdateTime == row.lastUpdatedTime && getVersionCode() == row.versionCode && isArchivedPackage() == row.isArchived

internal fun PackageInfo.sameInstallation(other: PackageInfo?): Boolean {
  if (other == null || !sameInstalledVersion(other)) return false
  val app = applicationInfo
  val old = other.applicationInfo
  return sharedUserId == other.sharedUserId && app?.flags == old?.flags && app?.enabled == old?.enabled &&
    app?.uid == old?.uid && app?.sourceDir == old?.sourceDir && app?.publicSourceDir == old?.publicSourceDir &&
    app?.splitSourceDirs.contentEquals(old?.splitSourceDirs) &&
    app?.let(FreezeUtils::isAppFrozen) == old?.let(FreezeUtils::isAppFrozen)
}

// Only the latest delta is retained. A subscriber that misses a revision must rebuild its rows.
data class PackageDisplayChange(val revision: Long = 0, val packages: Set<String> = emptySet())
