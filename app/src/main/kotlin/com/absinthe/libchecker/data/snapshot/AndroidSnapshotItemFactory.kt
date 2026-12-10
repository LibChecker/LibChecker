package com.absinthe.libchecker.data.snapshot

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.absinthe.libchecker.annotation.ACTIVITY
import com.absinthe.libchecker.database.entity.SnapshotItem
import com.absinthe.libchecker.domain.snapshot.SNAPSHOT_COMPONENT_FLAGS
import com.absinthe.libchecker.domain.snapshot.SnapshotItemFactory
import com.absinthe.libchecker.domain.snapshot.toPackageSnapshot
import com.absinthe.libchecker.utils.PackageUtils
import com.absinthe.libchecker.utils.extensions.getAppName
import com.absinthe.libchecker.utils.extensions.isArchivedPackage

class AndroidSnapshotItemFactory : SnapshotItemFactory {

  override fun create(packageManager: PackageManager, packageInfo: PackageInfo): SnapshotItem {
    val label = packageInfo.getAppName(packageManager).toString()
    if (packageInfo.isArchivedPackage()) return packageInfo.toPackageSnapshot(0, label)

    return packageInfo.toPackageSnapshot(
      timestamp = 0,
      label = label,
      components = PackageUtils.getPackageInfo(packageInfo.packageName, SNAPSHOT_COMPONENT_FLAGS),
      activityNames = PackageUtils.getComponentStringList(packageInfo.packageName, ACTIVITY, false)
    )
  }
}
