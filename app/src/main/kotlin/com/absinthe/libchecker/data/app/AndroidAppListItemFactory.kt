package com.absinthe.libchecker.data.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import com.absinthe.libchecker.database.entity.LCItem
import com.absinthe.libchecker.domain.app.feature.PackageFeatureDetector.scanFeatures
import com.absinthe.libchecker.domain.app.list.AppListItemFactory
import com.absinthe.libchecker.utils.elf.NativeLibraryAnalyzer
import com.absinthe.libchecker.utils.extensions.getAppName
import com.absinthe.libchecker.utils.extensions.getVersionCode
import com.absinthe.libchecker.utils.extensions.isArchivedPackage

class AndroidAppListItemFactory(context: Context) : AppListItemFactory {

  private val appContext = context.applicationContext

  override fun create(packageInfo: PackageInfo, delayInitFeatures: Boolean): LCItem {
    val applicationInfo =
      packageInfo.applicationInfo ?: throw IllegalArgumentException("ApplicationInfo is null")

    return LCItem(
      packageInfo.packageName,
      packageInfo.getAppName(appContext.packageManager).toString(),
      if (packageInfo.isArchivedPackage()) LCItem.ARCHIVED_VERSION_NAME else packageInfo.versionName.orEmpty(),
      packageInfo.getVersionCode(),
      packageInfo.firstInstallTime,
      packageInfo.lastUpdateTime,
      (applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) > 0,
      NativeLibraryAnalyzer.getAbi(packageInfo).toShort(),
      if (delayInitFeatures) -1 else packageInfo.scanFeatures().storedFlags,
      applicationInfo.targetSdkVersion.toShort(),
      variant = 0
    )
  }
}
