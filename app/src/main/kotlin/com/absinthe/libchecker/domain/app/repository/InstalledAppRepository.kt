package com.absinthe.libchecker.domain.app.repository

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.domain.app.model.AppInstallSource
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.packageinfo.InstalledPackageState
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

interface InstalledAppRepository {

  // Advances for package broadcasts and changed full refreshes, including missed broadcasts.
  val applicationRevision: StateFlow<Long>
  val packageChanges: SharedFlow<List<PackageChangeState>>

  // Compare by identity. Sources without stable installation tokens fall back to
  // the supplied instance, which consumers must not retain strongly.
  fun installationIdentity(info: PackageInfo): Any = info

  fun getApplicationList(forceUpdate: Boolean = false): List<PackageInfo>

  fun getInstalledPackages(flags: Int): List<PackageInfo>

  // A null result means absence was confirmed; failed reads must propagate.
  fun getFreshApplication(packageName: String): PackageInfo? = getApplicationMap(forceUpdate = true)[packageName]

  fun getApplicationMap(forceUpdate: Boolean = false): Map<String, PackageInfo>

  // Existing rows are a completeness hint for a cold refresh, not proof of installation.
  fun refreshApplicationMap(knownPackages: Set<String>): Map<String, PackageInfo> = getApplicationMap(forceUpdate = true)

  fun getApplicationCount(forceUpdate: Boolean = false): Int

  fun getRandomApplicationInfo(forceUpdate: Boolean = false): ApplicationInfo?

  fun getApexPackageNames(): Set<String>

  fun getPackageInfo(
    packageName: String,
    flags: Int = 0,
    resolveFrozenArchiveInfo: Boolean = true
  ): PackageInfo?

  fun isPackageInstalled(packageName: String): Boolean

  fun isPackagePreinstalled(packageName: String): Boolean

  fun getInstallSource(packageName: String): AppInstallSource?

  fun getPermissions(packageName: String): List<String>

  fun getPackageState(packageName: String): InstalledPackageState
}
