package com.absinthe.libchecker.compat

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import com.absinthe.libchecker.app.SystemServices
import com.absinthe.libchecker.utils.OsUtils
import kotlinx.coroutines.CancellationException
import timber.log.Timber

object PackageManagerCompat {
  fun getPackageInfo(packageName: String, flags: Int): PackageInfo = getPackageInfo(packageName, flags.toLong())

  fun getPackageInfo(packageName: String, flags: Long): PackageInfo {
    return if (OsUtils.atLeastT()) {
      SystemServices.packageManager.getPackageInfo(
        packageName,
        PackageManager.PackageInfoFlags.of(flags)
      )
    } else {
      SystemServices.packageManager.getPackageInfo(packageName, flags.toInt())
    }
  }

  fun getPackageArchiveInfo(archiveFilePath: String, flags: Int): PackageInfo? {
    return runCatching {
      if (OsUtils.atLeastT()) {
        SystemServices.packageManager.getPackageArchiveInfo(
          archiveFilePath,
          PackageManager.PackageInfoFlags.of(flags.toLong())
        )
      } else {
        SystemServices.packageManager.getPackageArchiveInfo(archiveFilePath, flags)
      }
    }.getOrNull()
  }

  fun getApplicationInfo(packageName: String, flags: Int): ApplicationInfo {
    return if (OsUtils.atLeastT()) {
      SystemServices.packageManager.getApplicationInfo(
        packageName,
        PackageManager.ApplicationInfoFlags.of(flags.toLong())
      )
    } else {
      SystemServices.packageManager.getApplicationInfo(packageName, flags)
    }
  }

  fun getInstalledPackages(flags: Long): List<PackageInfo> {
    return runCatching {
      if (OsUtils.atLeastT()) {
        SystemServices.packageManager.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags))
      } else {
        SystemServices.packageManager.getInstalledPackages(flags.toInt())
      }
    }.getOrElse { e ->
      if (e !is Exception) throw e
      if (e is CancellationException) throw e
      Timber.w(e, "Batch package lookup failed; reading packages individually")
      // Abort on any failed lookup: a partial list can delete valid app records.
      getInstalledApplications(flags).map { app -> getPackageInfo(app.packageName, flags) }
    }
  }

  fun getInstalledApplications(flags: Long): List<ApplicationInfo> {
    return if (OsUtils.atLeastT()) {
      SystemServices.packageManager.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(flags))
    } else {
      SystemServices.packageManager.getInstalledApplications(flags.toInt())
    }
  }

  fun queryIntentActivities(intent: Intent, flags: Int): List<ResolveInfo> {
    return if (OsUtils.atLeastT()) {
      SystemServices.packageManager.queryIntentActivities(
        intent,
        PackageManager.ResolveInfoFlags.of(flags.toLong())
      )
    } else {
      SystemServices.packageManager.queryIntentActivities(intent, flags)
    }
  }
}
