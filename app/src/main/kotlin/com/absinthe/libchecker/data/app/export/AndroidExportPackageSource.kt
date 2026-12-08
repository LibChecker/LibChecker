package com.absinthe.libchecker.data.app.export

import com.absinthe.libchecker.compat.PackageManagerCompat
import com.absinthe.libchecker.domain.app.list.export.ExportPackageSource
import com.absinthe.libchecker.utils.PackageUtils

internal class AndroidExportPackageSource : ExportPackageSource {
  override fun query(packageName: String, flags: Int) = PackageUtils.getPackageInfo(packageName, flags)
  override fun archive(path: String, flags: Int) = PackageManagerCompat.getPackageArchiveInfo(path, flags)
}
