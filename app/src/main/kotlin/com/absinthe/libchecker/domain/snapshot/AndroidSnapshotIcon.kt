package com.absinthe.libchecker.domain.snapshot

import android.content.pm.PackageInfo
import com.absinthe.libchecker.domain.snapshot.model.SnapshotPackageIconSource

/** Keep the exact installed package from the inventory used to prepare this list. */
internal data class AndroidSnapshotIcon(val packageInfo: PackageInfo) : SnapshotPackageIconSource.InstalledPackage {
  override val packageName: String get() = packageInfo.packageName
}
