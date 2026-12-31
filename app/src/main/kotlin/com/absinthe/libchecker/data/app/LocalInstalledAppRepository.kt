package com.absinthe.libchecker.data.app

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.app.SystemServices
import com.absinthe.libchecker.compat.PackageManagerCompat
import com.absinthe.libchecker.domain.app.model.AppInstallSource
import com.absinthe.libchecker.domain.app.model.PackageChangeState
import com.absinthe.libchecker.domain.app.packageinfo.InstalledPackageState
import com.absinthe.libchecker.domain.app.repository.InstalledAppRepository
import com.absinthe.libchecker.utils.FreezeUtils
import com.absinthe.libchecker.utils.OsUtils
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.extensions.isPreinstalled
import kotlinx.coroutines.flow.SharedFlow
import timber.log.Timber

class LocalInstalledAppRepository(
  private val appDataSource: AppDataSource,
  packageChangeObserver: LocalPackageChangeObserver
) : InstalledAppRepository {

  override val applicationRevision = appDataSource.applicationRevision
  override val packageChanges: SharedFlow<List<PackageChangeState>> = packageChangeObserver.packageChanges

  override fun installationIdentity(info: PackageInfo): Any = appDataSource.installationIdentity(info)

  override fun getApplicationList(forceUpdate: Boolean): List<PackageInfo> {
    return appDataSource.getApplicationList(forceUpdate)
  }

  override fun getInstalledPackages(flags: Int): List<PackageInfo> {
    val archivedPackagesFlag = if (OsUtils.atLeastV()) PackageManager.MATCH_ARCHIVED_PACKAGES else 0L
    val defaultFlags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES
    return runCatching {
      PackageManagerCompat.getInstalledPackages(
        (flags or defaultFlags).toLong() or archivedPackagesFlag
      ).map { packageInfo ->
        val applicationInfo = packageInfo.applicationInfo
        if (applicationInfo != null && FreezeUtils.isAppFrozen(applicationInfo)) {
          getPackageInfo(packageInfo.packageName, flags) ?: packageInfo
        } else {
          packageInfo
        }
      }
    }.onFailure {
      Timber.e(it)
    }.getOrDefault(emptyList())
  }

  override fun getFreshApplication(packageName: String): PackageInfo? = appDataSource.getFreshApplication(packageName)

  override fun getApplicationMap(forceUpdate: Boolean): Map<String, PackageInfo> {
    return appDataSource.getApplicationMap(forceUpdate)
  }

  override fun refreshApplicationMap(knownPackages: Set<String>): Map<String, PackageInfo> = appDataSource.refreshApplicationMap(knownPackages)

  override fun getApplicationCount(forceUpdate: Boolean): Int {
    return appDataSource.getApplicationCount(forceUpdate)
  }

  override fun getRandomApplicationInfo(forceUpdate: Boolean): ApplicationInfo? {
    return appDataSource.getRandomApplicationInfo(forceUpdate)
  }

  override fun getApexPackageNames(): Set<String> {
    return appDataSource.getApexPackageNames()
  }

  override fun getPackageInfo(
    packageName: String,
    flags: Int,
    resolveFrozenArchiveInfo: Boolean
  ): PackageInfo? {
    return runCatching {
      PackageUtils.getPackageInfo(packageName, flags, resolveFrozenArchiveInfo)
    }.getOrNull()
  }

  override fun isPackageInstalled(packageName: String): Boolean {
    return PackageUtils.isAppInstalled(packageName)
  }

  override fun isPackagePreinstalled(packageName: String): Boolean {
    return getPackageInfo(packageName)?.isPreinstalled() == true
  }

  override fun getInstallSource(packageName: String): AppInstallSource? {
    return runCatching {
      if (!OsUtils.atLeastR()) {
        @Suppress("DEPRECATION")
        val installer = SystemServices.packageManager.getInstallerPackageName(packageName)
        return@runCatching AppInstallSource(
          initiatingPackageName = null,
          originatingPackageName = null,
          installingPackageName = installer
        )
      }
      PackageUtils.getInstallSourceInfo(packageName)?.let {
        AppInstallSource(
          initiatingPackageName = it.initiatingPackageName,
          originatingPackageName = it.originatingPackageName,
          installingPackageName = it.installingPackageName
        )
      }
    }.onFailure {
      Timber.e(it)
    }.getOrNull()
  }

  override fun getPermissions(packageName: String): List<String> {
    return PackageUtils.getPermissionsList(packageName)
  }

  override fun getPackageState(packageName: String): InstalledPackageState {
    val packageInfo = getPackageInfo(packageName)
    return InstalledPackageState(
      packageInfo = packageInfo,
      isFrozen = packageInfo?.applicationInfo?.let { FreezeUtils.isAppFrozen(it) } ?: true
    )
  }
}
